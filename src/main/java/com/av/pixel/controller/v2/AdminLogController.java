package com.av.pixel.controller.v2;

import com.av.pixel.auth.AdminOnly;
import com.av.pixel.content.AdminLog;
import com.av.pixel.content.AdminLog.Page;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static com.av.pixel.mapper.ResponseMapper.response;

/** Who changed what. Only to read. */
@RestController
@AdminOnly(page = true)
@RequestMapping("/api/v2/admin/log")
@AllArgsConstructor
public class AdminLogController {

    private final AdminLog log;

    /** @param before what the page before gave as next */
    @GetMapping
    public ResponseEntity<Response<Page>> read (@RequestParam(required = false) String before) {
        return response(log.page(before), HttpStatus.OK);
    }
}
