package com.av.pixel.controller.v2;

import com.av.pixel.accounts.Consent;
import com.av.pixel.accounts.Me;
import com.av.pixel.accounts.MeJob;
import com.av.pixel.accounts.MeView;
import com.av.pixel.auth.Authenticated;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.offers.Offers;
import com.av.pixel.request.v2.ConsentRequest;
import com.av.pixel.request.v2.OfferSeenRequest;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static com.av.pixel.mapper.ResponseMapper.response;

/** For guests and for everybody who signed in, also with an older app. */
@RestController
@RequestMapping("/api/v2/me")
@Slf4j
@AllArgsConstructor
public class MeController {

    private final MeView meView;
    private final ObjectProvider<MeJob> jobs;
    private final Consent consent;
    private final Offers offers;

    /** @param opened true when somebody has just opened an app that can show offers. Only then a new one can begin */
    @GetMapping
    @Authenticated
    public ResponseEntity<Response<Me>> read (UserDTO userDTO, @RequestParam(required = false) String opened) {
        if ("true".equals(opened)) {
            try {
                offers.opened(userDTO.getCode());
            } catch (RuntimeException e) {
                // Without a new offer everything else still counts
                log.error("{} could not get an offer: {}", userDTO.getCode(), e.getClass().getSimpleName());
            }
        }
        return me(userDTO);
    }

    /** The card of an offer was seen or closed. Repeating is safe. */
    @PostMapping("/offer")
    @Authenticated
    public ResponseEntity<Response<Me>> offer (UserDTO userDTO, @RequestBody OfferSeenRequest request) {
        offers.seen(userDTO.getCode(), request.getId(), Boolean.TRUE.equals(request.getSeen()), Boolean.TRUE.equals(request.getHidden()));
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
