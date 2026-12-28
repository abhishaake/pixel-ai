package com.av.pixel.controller.v2;

import com.av.pixel.accounts.Consent;
import com.av.pixel.accounts.Me;
import com.av.pixel.accounts.MeJob;
import com.av.pixel.accounts.MeView;
import com.av.pixel.auth.Authenticated;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.request.v2.ConsentRequest;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.av.pixel.mapper.ResponseMapper.response;

/** For guests and for everybody who signed in, also with an older app. */
@RestController
@RequestMapping("/api/v2/me")
@AllArgsConstructor
public class MeController {

    private final MeView meView;
    private final ObjectProvider<MeJob> jobs;
    private final Consent consent;

    @GetMapping
    @Authenticated
    public ResponseEntity<Response<Me>> read (UserDTO userDTO) {
        return me(userDTO);
    }

    @PutMapping("/consent")
    @Authenticated
    public ResponseEntity<Response<Me>> agree (UserDTO userDTO, @RequestBody ConsentRequest request) {
        consent.give(userDTO.getCode(), request.getVersion());
        return me(userDTO);
    }

    @DeleteMapping("/consent")
    @Authenticated
    public ResponseEntity<Response<Me>> withdraw (UserDTO userDTO) {
        consent.withdraw(userDTO.getCode());
        return me(userDTO);
    }

    private ResponseEntity<Response<Me>> me (UserDTO userDTO) {
        MeJob job = jobs.getIfAvailable();
        Me me = meView.of(userDTO.getCode());
        return response(job == null ? me : me.with(job.current(userDTO.getCode())), HttpStatus.OK);
    }
}
