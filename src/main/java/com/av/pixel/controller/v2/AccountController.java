package com.av.pixel.controller.v2;

import com.av.pixel.accounts.AccountView;
import com.av.pixel.accounts.AccountView.Account;
import com.av.pixel.accounts.CreditList;
import com.av.pixel.accounts.Leaving;
import com.av.pixel.accounts.SignIn;
import com.av.pixel.auth.Authenticated;
import com.av.pixel.auth.OpenToAll;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.exception.Refusal;
import com.av.pixel.request.v2.DeleteAccountRequest;
import com.av.pixel.request.v2.IdentitySignInRequest;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static com.av.pixel.mapper.ResponseMapper.response;

@RestController
@RequestMapping("/api/v2/account")
@AllArgsConstructor
public class AccountController {

    private final SignIn signIn;
    private final AccountView accounts;
    private final CreditList credits;
    private final Leaving leaving;

    /** With the token of a guest, everything this guest has comes along. */
    @OpenToAll(reason = "sign-in, checks proof from Apple or Google")
    @PostMapping("/sign-in")
    public ResponseEntity<Response<SignIn.Answer>> signIn (@RequestBody IdentitySignInRequest request, @RequestHeader(value = "token", required = false) String token) {
        return response(signIn.signIn(request, token), HttpStatus.OK);
    }

    @Authenticated
    @GetMapping
    public ResponseEntity<Response<Account>> read (UserDTO userDTO) {
        return response(accounts.of(userDTO.getCode()), HttpStatus.OK);
    }

    @Authenticated
    @GetMapping("/credits")
    public ResponseEntity<Response<CreditList.Page>> credits (UserDTO userDTO, @RequestParam(required = false) String before) {
        return response(credits.page(userDTO.getCode(), before), HttpStatus.OK);
    }

    /** For guests too. It cannot be undone. */
    @Authenticated
    @PostMapping("/delete")
    public ResponseEntity<Response<Map<String, Object>>> delete (UserDTO userDTO, @RequestBody DeleteAccountRequest request) {
        if (!Boolean.TRUE.equals(request.getConfirm())) {
            throw new Refusal(HttpStatus.BAD_REQUEST, "form", "Please confirm that you want to delete everything.");
        }
        leaving.start(userDTO.getCode(), request.getAppleCode());
        return response(Map.of("done", true), HttpStatus.OK);
    }
}
