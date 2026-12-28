package com.av.pixel.controller.v2;

import com.av.pixel.auth.AdminOnly;
import com.av.pixel.auth.Authenticated;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.help.HelpRequest;
import com.av.pixel.help.HelpService;
import com.av.pixel.request.v2.AskRequest;
import com.av.pixel.request.v2.ReportRequest;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

import static com.av.pixel.mapper.ResponseMapper.response;

/** What users tell us, and where our team reads it. */
@RestController
@RequestMapping("/api/v2")
@AllArgsConstructor
public class HelpController {

    private final HelpService helpService;

    @PostMapping("/jobs/{id}/report")
    @Authenticated
    public ResponseEntity<Response<Map<String, Boolean>>> report (UserDTO userDTO, @PathVariable String id, @RequestBody ReportRequest request) {
        helpService.report(userDTO.getCode(), id, request.getReason(), request.getDetails());
        return response(Map.of("done", true), HttpStatus.OK);
    }

    @PostMapping("/help")
    @Authenticated
    public ResponseEntity<Response<Map<String, Boolean>>> ask (UserDTO userDTO, @RequestBody AskRequest request) {
        helpService.ask(userDTO.getCode(), request.getTopic(), request.getText(), request.getJob());
        return response(Map.of("done", true), HttpStatus.OK);
    }

    @GetMapping("/admin/help")
    @AdminOnly(page = true)
    public ResponseEntity<Response<List<HelpRequest>>> open () {
        return response(helpService.open(), HttpStatus.OK);
    }

    @PostMapping("/admin/help/{id}/done")
    @AdminOnly(page = true)
    public ResponseEntity<Response<Map<String, Boolean>>> done (@PathVariable String id) {
        helpService.done(id);
        return response(Map.of("done", true), HttpStatus.OK);
    }
}
