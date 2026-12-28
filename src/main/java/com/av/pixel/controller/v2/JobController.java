package com.av.pixel.controller.v2;

import com.av.pixel.accounts.Me;
import com.av.pixel.accounts.MeView;
import com.av.pixel.auth.Authenticated;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.jobs.Job;
import com.av.pixel.jobs.JobService;
import com.av.pixel.jobs.JobService.Started;
import com.av.pixel.library.ItemPage;
import com.av.pixel.notices.Activities;
import com.av.pixel.request.v2.ActivityRequest;
import com.av.pixel.request.v2.StartJobRequest;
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

import java.util.LinkedHashMap;
import java.util.Map;

import static com.av.pixel.mapper.ResponseMapper.response;

/** Items somebody makes from an effect or from an own idea. */
@RestController
@RequestMapping("/api/v2/jobs")
@AllArgsConstructor
public class JobController {

    private final JobService jobService;
    private final MeView meView;
    private final Activities activities;

    /** 201 when it began, 200 when the same request came before. */
    @PostMapping
    @Authenticated
    public ResponseEntity<Response<Map<String, Object>>> start (UserDTO userDTO, @RequestBody StartJobRequest request) {
        Started started = jobService.start(userDTO.getCode(), request);
        return response(withMe(userDTO, started.job()), started.isNew() ? HttpStatus.CREATED : HttpStatus.OK);
    }

    /** One page of the Library, newest first. */
    @GetMapping
    @Authenticated
    public ResponseEntity<Response<ItemPage>> list (UserDTO userDTO, @RequestParam(required = false) String kind, @RequestParam(required = false) String before) {
        return response(jobService.list(userDTO.getCode(), kind, before), HttpStatus.OK);
    }

    @GetMapping("/{id}")
    @Authenticated
    public ResponseEntity<Response<Map<String, Object>>> read (UserDTO userDTO, @PathVariable String id) {
        return response(withMe(userDTO, jobService.read(userDTO.getCode(), id)), HttpStatus.OK);
    }

    @PostMapping("/{id}/seen")
    @Authenticated
    public ResponseEntity<Response<Me>> seen (UserDTO userDTO, @PathVariable String id) {
        jobService.seen(userDTO.getCode(), id);
        return response(me(userDTO), HttpStatus.OK);
    }

    /** The lock screen of this phone shows how far the item is. When it is not kept, the app ends that itself. */
    @PutMapping("/{id}/activity")
    @Authenticated
    public ResponseEntity<Response<Map<String, Boolean>>> activity (UserDTO userDTO, @PathVariable String id, @RequestBody ActivityRequest request) {
        Job job = jobService.running(userDTO.getCode(), id);
        return response(Map.of("kept", activities.keep(job, request.getToken(), Boolean.TRUE.equals(request.getSandbox()))), HttpStatus.OK);
    }

    @DeleteMapping("/{id}")
    @Authenticated
    public ResponseEntity<Response<Me>> delete (UserDTO userDTO, @PathVariable String id) {
        jobService.delete(userDTO.getCode(), id);
        return response(me(userDTO), HttpStatus.OK);
    }

    /** The credits come along, so the app needs only this one answer. */
    private Map<String, Object> withMe (UserDTO userDTO, Map<String, Object> job) {
        Map<String, Object> answer = new LinkedHashMap<>(job);
        answer.put("me", meView.of(userDTO.getCode()));
        return answer;
    }

    private Me me (UserDTO userDTO) {
        return meView.of(userDTO.getCode()).with(jobService.current(userDTO.getCode()));
    }
}
