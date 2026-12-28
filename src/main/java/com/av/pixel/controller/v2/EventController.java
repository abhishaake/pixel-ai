package com.av.pixel.controller.v2;

import com.av.pixel.auth.Authenticated;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.numbers.Events;
import com.av.pixel.request.v2.EventsRequest;
import com.av.pixel.request.v2.OpenedRequest;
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

/** Our own few counts. Nothing about it is worth an error in the app. */
@RestController
@RequestMapping("/api/v2")
@AllArgsConstructor
public class EventController {

    private final Events events;

    @PostMapping("/events")
    @Authenticated
    public ResponseEntity<Response<Map<String, Object>>> add (UserDTO userDTO, @RequestBody EventsRequest request) {
        events.add(userDTO.getCode(), request.getNames());
        return response(Map.of(), HttpStatus.OK);
    }

    /** A message was tapped. */
    @PostMapping("/opened")
    @Authenticated
    public ResponseEntity<Response<Map<String, Object>>> opened (UserDTO userDTO, @RequestBody OpenedRequest request) {
        events.opened(userDTO.getCode(), request.getKind(), request.getId());
        return response(Map.of(), HttpStatus.OK);
    }
}
