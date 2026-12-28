package com.av.pixel.controller.v2;

import com.av.pixel.accounts.ClientAddress;
import com.av.pixel.accounts.Guests;
import com.av.pixel.accounts.Guests.Session;
import com.av.pixel.auth.Authenticated;
import com.av.pixel.auth.OpenToAll;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.response.base.Response;
import com.av.pixel.service.UserTokenService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static com.av.pixel.mapper.ResponseMapper.response;

@RestController
@RequestMapping("/api/v2/session")
@AllArgsConstructor
public class SessionController {

    private final Guests guests;
    private final UserTokenService tokens;

    /** The token is given out only here. */
    @OpenToAll(reason = "starts a guest without credits, limited for each address")
    @PostMapping
    public ResponseEntity<Response<Session>> start (HttpServletRequest request) {
        return response(guests.start(ClientAddress.of(request)), HttpStatus.OK);
    }

    /** Signs out on this phone only. A guest cannot come back afterwards. */
    @Authenticated
    @DeleteMapping
    public ResponseEntity<Response<Map<String, Object>>> end (UserDTO userDTO) {
        tokens.expireToken(userDTO.getAccessToken());
        return response(Map.of("done", true), HttpStatus.OK);
    }
}
