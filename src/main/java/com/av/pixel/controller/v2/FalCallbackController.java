package com.av.pixel.controller.v2;

import com.av.pixel.auth.OpenToAll;
import com.av.pixel.engines.FalSignature;
import com.av.pixel.engines.Finished;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

/** fal says that something is finished. The message only wakes the job up: the result is always asked for with our key. */
@RestController
@RequestMapping("/api/v2/callbacks")
@AllArgsConstructor
@Slf4j
public class FalCallbackController {

    private static final int LARGEST = 1024 * 1024;

    private final FalSignature signature;
    private final ObjectProvider<Finished> finished;

    @OpenToAll(reason = "called by the AI company, checks its signature")
    @PostMapping("/fal/{jobKey}/{secret}")
    public ResponseEntity<Void> finished (@PathVariable String jobKey, @PathVariable String secret, HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(LARGEST + 1);
        if (body.length > LARGEST) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
        }
        String requestId = request.getHeader("X-Fal-Webhook-Request-Id");
        if (!signature.isGood(requestId, request.getHeader("X-Fal-Webhook-User-Id"), request.getHeader("X-Fal-Webhook-Timestamp"),
                request.getHeader("X-Fal-Webhook-Signature"), body)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        try {
            String id = queueId(body, requestId);
            finished.ifAvailable(listener -> listener.finished(jobKey, secret, id));
        } catch (RuntimeException e) {
            // The job also looks by itself, so a repeat is not needed
            log.error("A message of the AI company could not be used: {}", e.getClass().getSimpleName());
        }
        return ResponseEntity.ok().build();
    }

    /** The body has the id that the queue knows. The header is only for the signature. */
    private static String queueId (byte[] body, String header) {
        try {
            String id = new ObjectMapper().readTree(body).path("request_id").textValue();
            return id == null ? header : id;
        } catch (IOException e) {
            return header;
        }
    }
}
