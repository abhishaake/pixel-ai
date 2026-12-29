package com.av.pixel.controller.v2;

import com.av.pixel.accounts.Me;
import com.av.pixel.accounts.MeJob;
import com.av.pixel.accounts.MeView;
import com.av.pixel.auth.Authenticated;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.offers.Offers;
import com.av.pixel.payments.ApplePurchases;
import com.av.pixel.payments.ApplePurchases.Taken;
import com.av.pixel.request.v2.ApplePurchaseRequest;
import com.av.pixel.request.v2.UnfinishedRequest;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static com.av.pixel.mapper.ResponseMapper.response;

@RestController
@RequestMapping("/api/v2/purchases")
@AllArgsConstructor
public class PurchaseController {

    private final ApplePurchases purchases;
    private final MeView meView;
    private final MeJob jobs;
    private final Offers offers;

    /**
     * @param state   added, before, used or refunded: the app finishes the purchase with Apple. unknown or later: it does not
     * @param credits what this purchase gave
     */
    public record Answer (String state, int credits, Me me) {
    }

    /** Sending a purchase again is safe. */
    @PostMapping("/apple")
    @Authenticated
    public ResponseEntity<Response<Answer>> apple (UserDTO userDTO, @RequestBody ApplePurchaseRequest request) {
        String userCode = userDTO.getCode();
        Taken taken = purchases.take(userCode, request.getSignedTransaction());
        return response(new Answer(taken.state().name().toLowerCase(), taken.credits(), meView.of(userCode).with(jobs.current(userCode))), HttpStatus.OK);
    }

    /** The payment window was closed, or the payment failed. The answer never tells whether we remember it. */
    @PostMapping("/unfinished")
    @Authenticated
    public ResponseEntity<Response<Map<String, Object>>> unfinished (UserDTO userDTO, @RequestBody UnfinishedRequest request) {
        offers.unfinished(userDTO.getCode(), request.getProductId(), request.getAgo());
        return response(Map.of(), HttpStatus.OK);
    }
}
