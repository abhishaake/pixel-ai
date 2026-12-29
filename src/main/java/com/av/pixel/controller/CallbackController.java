package com.av.pixel.controller;

import com.av.pixel.auth.OpenToAll;
import com.av.pixel.service.CallbackService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@AllArgsConstructor
@Slf4j
@RequestMapping("/api/v1/callback")
public class CallbackController {

    CallbackService callbackService;

    @OpenToAll(reason = "called by AdMob, checks its signature")
    @GetMapping("/ad")
    public ResponseEntity<Void> handleAdCallback (HttpServletRequest servletRequest) {
        return ResponseEntity.status(callbackService.handleAdCallback(servletRequest.getQueryString())).build();
    }
}
