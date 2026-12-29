package com.av.pixel.controller.v2;

import com.av.pixel.accounts.Me;
import com.av.pixel.accounts.MeView;
import com.av.pixel.auth.Authenticated;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.jobs.JobService;
import com.av.pixel.library.ItemPage;
import com.av.pixel.library.OldItems;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static com.av.pixel.mapper.ResponseMapper.response;

/** The part of the Library that somebody made with the old app. */
@RestController
@RequestMapping("/api/v2/library/old")
@AllArgsConstructor
public class OldItemController {

    private final OldItems oldItems;
    private final JobService jobService;
    private final MeView meView;

    @GetMapping
    @Authenticated
    public ResponseEntity<Response<ItemPage>> list (UserDTO userDTO, @RequestParam(required = false) String kind, @RequestParam(required = false) String before) {
        return response(oldItems.list(userDTO.getCode(), kind, before), HttpStatus.OK);
    }

    @GetMapping("/{id}")
    @Authenticated
    public ResponseEntity<Response<Map<String, Object>>> read (UserDTO userDTO, @PathVariable String id) {
        return response(oldItems.read(userDTO.getCode(), id), HttpStatus.OK);
    }

    @DeleteMapping("/{id}")
    @Authenticated
    public ResponseEntity<Response<Me>> delete (UserDTO userDTO, @PathVariable String id) {
        oldItems.delete(userDTO.getCode(), id);
        return response(meView.of(userDTO.getCode()).with(jobService.current(userDTO.getCode())), HttpStatus.OK);
    }
}
