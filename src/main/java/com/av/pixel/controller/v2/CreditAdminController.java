package com.av.pixel.controller.v2;

import com.av.pixel.accounts.People;
import com.av.pixel.accounts.People.Person;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.auth.AdminOnly;
import com.av.pixel.credits.Gifts;
import com.av.pixel.credits.Wallet.Balance;
import com.av.pixel.request.v2.GiftRequest;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static com.av.pixel.mapper.ResponseMapper.response;

@RestController
@AdminOnly(page = true)
@RequestMapping("/api/v2/admin/users")
@AllArgsConstructor
public class CreditAdminController {

    private final Gifts gifts;
    private final People people;
    private final StoppedUsers stopped;

    @GetMapping("/{userCode}")
    public ResponseEntity<Response<Person>> read (@PathVariable String userCode) {
        return response(people.find(userCode), HttpStatus.OK);
    }

    /** To make good what went wrong. Sending the same id again is safe. */
    @PostMapping("/{userCode}/credits")
    public ResponseEntity<Response<Balance>> give (@PathVariable String userCode, @RequestBody GiftRequest request) {
        return response(gifts.give(userCode, request.getId(), request.getCredits(), request.getReason()), HttpStatus.OK);
    }

    public record StopRequest (String reason) {
    }

    /**
     * For somebody who misuses the app.
     *
     * @param on      false lets this person make new things again
     * @param reason  scripts may still send it like this. The page sends it as a body, because addresses are written into logs
     */
    @PostMapping("/{userCode}/stop")
    public ResponseEntity<Response<Person>> stop (@PathVariable String userCode, @RequestParam boolean on, @RequestParam(required = false) String reason,
                                                  @RequestBody(required = false) StopRequest request) {
        stopped.change(userCode, on, request == null ? reason : request.reason());
        return response(people.find(userCode), HttpStatus.OK);
    }
}
