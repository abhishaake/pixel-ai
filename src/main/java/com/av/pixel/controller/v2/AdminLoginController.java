package com.av.pixel.controller.v2;

import com.av.pixel.auth.AdminOnly;
import com.av.pixel.auth.admin.AdminLogin;
import com.av.pixel.auth.admin.AdminPage;
import com.av.pixel.exception.Error;
import com.av.pixel.response.base.Response;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.av.pixel.mapper.ResponseMapper.response;

/** For tools/admin-login.sh. Needs the admin key and a request that comes from the server itself, so never through the website. */
@RestController
@RequestMapping("/api/v2/admin/login")
@AllArgsConstructor
@AdminOnly
public class AdminLoginController {

    private final AdminLogin login;

    /** The password as plain text, so that a shell needs no JSON. */
    @PostMapping(path = "/password", consumes = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<Response<Boolean>> password (@RequestBody String password, HttpServletRequest request) {
        onlyFromHere(request);
        login.setPassword(password);
        return response(true, HttpStatus.OK);
    }

    @PostMapping("/unlock")
    public ResponseEntity<Response<Boolean>> unlock (HttpServletRequest request) {
        onlyFromHere(request);
        login.unlock();
        return response(true, HttpStatus.OK);
    }

    private static void onlyFromHere (HttpServletRequest request) {
        if (!AdminPage.isFromHere(request)) {
            throw new Error(HttpStatus.NOT_FOUND, "This works only on the server itself");
        }
    }
}
