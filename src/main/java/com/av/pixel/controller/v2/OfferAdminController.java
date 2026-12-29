package com.av.pixel.controller.v2;

import com.av.pixel.auth.AdminOnly;
import com.av.pixel.notices.OfferMail;
import com.av.pixel.offers.OfferDesk;
import com.av.pixel.request.v2.OfferMessagesRequest;
import com.av.pixel.request.v2.OfferRequest;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.av.pixel.mapper.ResponseMapper.response;

/** The special offer for people who almost bought. */
@RestController
@AdminOnly(page = true)
@RequestMapping("/api/v2/admin/offer")
@AllArgsConstructor
public class OfferAdminController {

    private final OfferDesk desk;
    private final OfferMail mail;

    @GetMapping
    public ResponseEntity<Response<OfferDesk.View>> read () {
        return response(desk.view(), HttpStatus.OK);
    }

    @PutMapping
    public ResponseEntity<Response<OfferDesk.View>> save (@RequestBody OfferRequest request) {
        return response(desk.save(request), HttpStatus.OK);
    }

    /** Who can get a message about a lower price now. */
    @GetMapping("/people")
    public ResponseEntity<Response<OfferMail.View>> people () {
        return response(mail.view(), HttpStatus.OK);
    }

    /** Only to the people that are named. */
    @PostMapping("/messages")
    public ResponseEntity<Response<OfferMail.View>> send (@RequestBody OfferMessagesRequest request) {
        return response(mail.send(request.getCodes()), HttpStatus.OK);
    }
}
