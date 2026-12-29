package com.av.pixel.controller.v2;

import com.av.pixel.accounts.ClientAddress;
import com.av.pixel.auth.OpenToAll;
import com.av.pixel.numbers.Steps;
import com.av.pixel.response.base.Response;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static com.av.pixel.mapper.ResponseMapper.response;

/** Which steps phones reached, for the page Funnel. */
@RestController
@RequestMapping("/api/v2/steps")
@AllArgsConstructor
public class StepController {

    private final Steps steps;

    /** The body is read by Steps and not by Spring, which would refuse what it does not understand. */
    @OpenToAll(reason = "counts also before the permission and without a session. Only adds to sums, limited for each network")
    @PostMapping
    public ResponseEntity<Response<Map<String, Object>>> add (HttpServletRequest request, @RequestBody(required = false) byte[] body) {
        steps.add(ClientAddress.of(request), body);
        return response(Map.of(), HttpStatus.OK);
    }
}
