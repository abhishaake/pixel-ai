package com.av.pixel.controller.v2;

import com.av.pixel.accounts.ClientAddress;
import com.av.pixel.auth.OpenToAll;
import com.av.pixel.auth.admin.AdminCaller;
import com.av.pixel.auth.admin.AdminLogin;
import com.av.pixel.auth.admin.AdminPage;
import com.av.pixel.auth.admin.AdminSession;
import com.av.pixel.auth.admin.AdminSessions;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.ContentConfig;
import com.av.pixel.engines.Engine;
import com.av.pixel.engines.Engines;
import com.av.pixel.exception.Error;
import com.av.pixel.jobs.TestDay;
import com.av.pixel.response.base.Response;
import com.av.pixel.safety.Ffmpeg;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.AllArgsConstructor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.av.pixel.mapper.ResponseMapper.response;

/** Sign-in to the admin page. While the page is off, {@code AdminPageFilter} hides this address. */
@RestController
@RequestMapping("/api/v2/admin/session")
@AllArgsConstructor
public class AdminSessionController {

    private static final double MICROS = 1_000_000;

    private final AdminPage page;
    private final AdminSessions sessions;
    private final AdminLogin login;
    private final AdminLog adminLog;
    private final ContentConfig config;
    private final Ffmpeg ffmpeg;
    private final Engines engines;
    private final MongoTemplate mongoTemplate;

    /**
     * First email and password, then the code from the mail alone.
     *
     * @param local true instead of all that, when this server lets this computer in
     * @param code  then the one from the log of the server, new after each start
     */
    public record SignIn (String email, String password, Boolean local, String code) {

        @Override
        public String toString () {
            return "SignIn";
        }
    }

    @OpenToAll(reason = "tells the admin page whether somebody is signed in, and how to")
    @GetMapping
    public ResponseEntity<Response<Map<String, Object>>> read (HttpServletRequest request, HttpServletResponse response) {
        AdminSession session = sessions.find(request);
        if (session != null) {
            return response(signedIn(session), HttpStatus.OK);
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("signedIn", false);
        answer.put("local", page.isLocal());
        if (!page.isLocal()) {
            answer.put("ready", login.hasPassword());
            answer.put("codeSent", login.isWaiting(sessions.started(request)));
        }
        return response(answer, HttpStatus.OK);
    }

    @OpenToAll(reason = "lets in only who knows the password and gets the code by mail, 3 wrong tries, or knows the code from the log of a test server")
    @PostMapping
    public ResponseEntity<Response<Map<String, Object>>> start (@RequestBody SignIn body, HttpServletRequest request, HttpServletResponse response) {
        if (!page.isFromPage(request)) {
            return notFromPage();
        }
        String email;
        if (page.isLocal()) {
            if (!Boolean.TRUE.equals(body.local())) {
                throw new Error("This server only knows the sign-in for this computer");
            }
            if (!page.isLocalCode(body.code())) {
                return response(HttpStatus.FORBIDDEN, "code", "This is not the code of this server. It stands in its log, and it is a new one after each start.");
            }
            email = AdminPage.LOCAL;
        } else if (body.password() != null) {
            login.password(body.email(), body.password(), sessions.start(request, response), ClientAddress.of(request));
            return response(Map.of("signedIn", false, "codeSent", true), HttpStatus.OK);
        } else if (body.code() != null) {
            email = login.code(body.code(), sessions.started(request), ClientAddress.of(request));
        } else {
            throw new Error("The password is missing");
        }
        AdminSession session = sessions.open(email, request, response);
        AdminCaller.set(request, email);
        adminLog.write("sign in", "until " + session.getEnds().toInstant());
        return response(signedIn(session), HttpStatus.OK);
    }

    @OpenToAll(reason = "ends only the session of the one who asks, also when it is over already")
    @DeleteMapping
    public ResponseEntity<Response<Boolean>> end (HttpServletRequest request, HttpServletResponse response) {
        if (!page.isFromPage(request)) {
            return notFromPage();
        }
        AdminSession session = sessions.end(request, response);
        if (session != null) {
            AdminCaller.set(request, session.getEmail());
            adminLog.write("sign out", "");
        }
        return response(true, HttpStatus.OK);
    }

    private static <T> ResponseEntity<Response<T>> notFromPage () {
        return response(HttpStatus.FORBIDDEN, "origin", "This did not come from the admin page.");
    }

    private Map<String, Object> signedIn (AdminSession session) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("signedIn", true);
        answer.put("email", session.getEmail());
        answer.put("ends", session.getEnds());
        answer.put("channel", config.getChannel());
        answer.put("storage", config.isOn());
        answer.put("ffmpeg", ffmpeg.isThere());
        Engine fal = engines.of("fal");
        answer.put("ai", fal != null && fal.isOn());
        TestDay today = mongoTemplate.findById(LocalDate.now(ZoneOffset.UTC).toString(), TestDay.class);
        answer.put("tests", Map.of("limitUsd", page.testsPerDayMicros() / MICROS, "spentUsd", today == null ? 0 : today.getSpent() / MICROS));
        return answer;
    }
}
