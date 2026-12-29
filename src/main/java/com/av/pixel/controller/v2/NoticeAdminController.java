package com.av.pixel.controller.v2;

import com.av.pixel.auth.AdminOnly;
import com.av.pixel.notices.NoticeDesk;
import com.av.pixel.notices.Suggestions;
import com.av.pixel.numbers.Funnel;
import com.av.pixel.numbers.Numbers;
import com.av.pixel.request.v2.FeaturesRequest;
import com.av.pixel.request.v2.MessagesRequest;
import com.av.pixel.request.v2.SuggestionRequest;
import com.av.pixel.request.v2.SuggestionTestRequest;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static com.av.pixel.mapper.ResponseMapper.response;

/** Ideas for phones, the texts of messages, what is switched on, how many people came back, and where phones are lost. */
@RestController
@AdminOnly(page = true)
@RequestMapping("/api/v2/admin")
@AllArgsConstructor
public class NoticeAdminController {

    private final Suggestions suggestions;
    private final NoticeDesk desk;
    private final Numbers numbers;
    private final Funnel funnel;

    @GetMapping("/suggestions")
    public ResponseEntity<Response<Suggestions.All>> suggestions () {
        return response(suggestions.all(), HttpStatus.OK);
    }

    @PutMapping("/suggestions/{id}")
    public ResponseEntity<Response<Suggestions.View>> save (@PathVariable String id, @RequestBody SuggestionRequest request) {
        return response(suggestions.save(id, request), HttpStatus.OK);
    }

    /** Waits for Apple. */
    @PostMapping("/suggestions/{id}/test")
    public ResponseEntity<Response<Map<String, Integer>>> test (@PathVariable String id, @RequestBody SuggestionTestRequest request) {
        return response(Map.of("sent", suggestions.test(id, request.getUser())), HttpStatus.OK);
    }

    @PostMapping("/suggestions/{id}/start")
    public ResponseEntity<Response<Suggestions.View>> start (@PathVariable String id) {
        return response(suggestions.start(id), HttpStatus.OK);
    }

    @PostMapping("/suggestions/{id}/stop")
    public ResponseEntity<Response<Suggestions.View>> stop (@PathVariable String id) {
        return response(suggestions.stop(id), HttpStatus.OK);
    }

    @DeleteMapping("/suggestions/{id}")
    public ResponseEntity<Response<Boolean>> delete (@PathVariable String id) {
        suggestions.delete(id);
        return response(true, HttpStatus.OK);
    }

    @GetMapping("/messages")
    public ResponseEntity<Response<NoticeDesk.Texts>> messages () {
        return response(desk.messages(), HttpStatus.OK);
    }

    @PutMapping("/messages")
    public ResponseEntity<Response<NoticeDesk.Texts>> save (@RequestBody MessagesRequest request) {
        return response(desk.save(request), HttpStatus.OK);
    }

    @GetMapping("/features")
    public ResponseEntity<Response<NoticeDesk.Shown>> features () {
        return response(desk.features(), HttpStatus.OK);
    }

    @PutMapping("/features")
    public ResponseEntity<Response<NoticeDesk.Shown>> save (@RequestBody FeaturesRequest request) {
        return response(desk.save(request), HttpStatus.OK);
    }

    /** @param days 7, 30 or 90 */
    @GetMapping("/numbers")
    public ResponseEntity<Response<Numbers.Report>> numbers (@RequestParam(defaultValue = "30") int days) {
        return response(numbers.of(days), HttpStatus.OK);
    }

    /** @param days 7, 30 or 90 */
    @GetMapping("/funnel")
    public ResponseEntity<Response<Funnel.Report>> funnel (@RequestParam(defaultValue = "30") int days) {
        return response(funnel.of(days), HttpStatus.OK);
    }
}
