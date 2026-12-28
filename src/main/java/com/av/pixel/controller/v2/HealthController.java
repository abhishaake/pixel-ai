package com.av.pixel.controller.v2;

import com.av.pixel.auth.AdminOnly;
import com.av.pixel.health.Health;
import com.av.pixel.health.Health.Report;
import com.av.pixel.health.Health.Switch;
import com.av.pixel.health.Notes;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static com.av.pixel.mapper.ResponseMapper.response;

/** How the 8.0 app is doing, and what can be switched off when it is not doing well. */
@RestController
@AdminOnly(page = true)
@RequestMapping("/api/v2/admin")
@AllArgsConstructor
public class HealthController {

    private final Health health;
    private final Notes notes;

    @GetMapping("/health")
    public ResponseEntity<Response<Report>> read () {
        return response(health.read(), HttpStatus.OK);
    }

    @PostMapping("/switches/{id}")
    public ResponseEntity<Response<List<Switch>>> turn (@PathVariable String id, @RequestParam boolean on) {
        return response(health.turn(id, on), HttpStatus.OK);
    }

    @PostMapping("/notes/{id}/done")
    public ResponseEntity<Response<Boolean>> done (@PathVariable String id) {
        notes.done(id);
        return response(true, HttpStatus.OK);
    }
}
