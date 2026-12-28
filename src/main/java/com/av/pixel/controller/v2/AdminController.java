package com.av.pixel.controller.v2;

import com.av.pixel.auth.AdminOnly;
import com.av.pixel.response.base.Response;
import com.av.pixel.service.UserTokenService;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static com.av.pixel.mapper.ResponseMapper.response;

@RestController
@AdminOnly
@RequestMapping("/api/v2/admin")
@AllArgsConstructor
public class AdminController {

    private final UserTokenService userTokenService;

    /**
     * Run once after this version goes live, because session tokens could be read from outside before it.
     *
     * @param guests true also ends the sessions of guests, who then lose everything they have
     */
    @PostMapping("/sign-out-everyone")
    public ResponseEntity<Response<Long>> signOutEveryone (@RequestParam(defaultValue = "false") boolean guests) {
        return response(userTokenService.expireAllTokens(guests), HttpStatus.OK);
    }
}
