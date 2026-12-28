package com.av.pixel.auth.admin;

import com.av.pixel.auth.Interceptor;
import com.av.pixel.helper.UserTokenHelper;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.regex.Pattern;

/** Who is signed in on the admin page. The browser has a random cookie that no script can read. */
@Component
@Slf4j
public class AdminSessions {

    static final String COOKIE = "admin";
    /** Ties a sign-in at Google to the browser that asked for it. */
    static final String START = "admin-start";
    private static final String PATH = "/api/v2/admin";
    private static final Pattern RANDOM = Pattern.compile("[A-Za-z0-9_-]{43}");

    private static final Duration LASTS = Duration.ofHours(12);
    private static final Duration IDLE = Duration.ofHours(2);
    private static final Duration NOTE_USE = Duration.ofMinutes(1);
    private static final Duration START_LASTS = Duration.ofMinutes(10);

    private final MongoTemplate mongoTemplate;
    private final AdminPage page;
    private final Clock clock;

    @Autowired
    public AdminSessions (MongoTemplate mongoTemplate, AdminPage page) {
        this(mongoTemplate, page, Clock.systemUTC());
    }

    AdminSessions (MongoTemplate mongoTemplate, AdminPage page, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.page = page;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void createIndex () {
        try {
            mongoTemplate.indexOps(AdminSession.class).ensureIndex(new Index("ends", Sort.Direction.ASC).named("ends_expires").expire(Duration.ZERO));
        } catch (Exception e) {
            log.error("[CRITICAL] Index could not be created on admin_sessions: {}", e.getMessage());
        }
    }

    /** @return null when nobody is signed in, or not any more */
    public AdminSession find (HttpServletRequest request) {
        String value = value(request, COOKIE);
        AdminSession session = value == null ? null : mongoTemplate.findById(UserTokenHelper.hash(value), AdminSession.class);
        if (session == null) {
            return null;
        }
        Instant now = clock.instant();
        if (!now.isBefore(session.getEnds().toInstant()) || !now.isBefore(session.getUsed().toInstant().plus(IDLE)) || !page.mayEnter(session.getEmail())) {
            mongoTemplate.remove(mine(session), AdminSession.class);
            return null;
        }
        if (!now.isBefore(session.getUsed().toInstant().plus(NOTE_USE))) {
            mongoTemplate.updateFirst(mine(session), Update.update("used", Date.from(now)), AdminSession.class);
        }
        return session;
    }

    /** Only after somebody proved who they are. */
    public AdminSession open (String email, HttpServletRequest request, HttpServletResponse response) {
        remove(request);
        String value = UserTokenHelper.generateToken();
        Instant now = clock.instant();
        AdminSession session = mongoTemplate.insert(new AdminSession().setId(UserTokenHelper.hash(value)).setEmail(email)
                .setCreated(Date.from(now)).setUsed(Date.from(now)).setEnds(Date.from(now.plus(LASTS))));
        setCookie(response, COOKIE, value, LASTS);
        setCookie(response, START, "", Duration.ZERO);
        return session;
    }

    /** @return the session that is over now, or null when there was none */
    public AdminSession end (HttpServletRequest request, HttpServletResponse response) {
        AdminSession session = remove(request);
        setCookie(response, COOKIE, "", Duration.ZERO);
        return session;
    }

    private AdminSession remove (HttpServletRequest request) {
        AdminSession session = find(request);
        if (session != null) {
            mongoTemplate.remove(mine(session), AdminSession.class);
        }
        return session;
    }

    /**
     * Begins a sign-in at Google. A second tab gets the same, or the first one could not finish any more.
     *
     * @return what Google has to put into the token as nonce
     */
    public String start (HttpServletRequest request, HttpServletResponse response) {
        String known = value(request, START);
        String value = known == null ? UserTokenHelper.generateToken() : known;
        setCookie(response, START, value, START_LASTS);
        return UserTokenHelper.hash(value);
    }

    /** @return the nonce this browser was given, or null when that was too long ago */
    public String nonce (HttpServletRequest request) {
        String value = value(request, START);
        return value == null ? null : UserTokenHelper.hash(value);
    }

    private static Query mine (AdminSession session) {
        return Query.query(Criteria.where("_id").is(session.getId()));
    }

    private static String value (HttpServletRequest request, String name) {
        Cookie cookie = Interceptor.getCookie(request, name);
        return cookie != null && cookie.getValue() != null && RANDOM.matcher(cookie.getValue()).matches() ? cookie.getValue() : null;
    }

    private void setCookie (HttpServletResponse response, String name, String value, Duration lasts) {
        // Safari refuses Secure on http, which only this computer uses.
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(name, value).httpOnly(true).secure(!page.isLocal())
                .sameSite("Strict").path(PATH).maxAge(lasts).build().toString());
    }
}
