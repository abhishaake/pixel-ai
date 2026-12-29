package com.av.pixel.controller.v2;

import com.av.pixel.auth.AdminOnly;
import com.av.pixel.content.SampleMaker.Sample;
import com.av.pixel.exception.Error;
import com.av.pixel.jobs.EffectTests;
import com.av.pixel.jobs.EffectTests.File;
import com.av.pixel.jobs.EffectTests.Price;
import com.av.pixel.jobs.EffectTests.View;
import com.av.pixel.jobs.EffectTests.Wish;
import com.av.pixel.jobs.TestPhoto;
import com.av.pixel.response.base.Response;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AllArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static com.av.pixel.mapper.ResponseMapper.response;

/** Tries out effects from the drafts. {@link #start} is the only address of the page that spends money. */
@RestController
@AdminOnly(page = true)
@RequestMapping("/api/v2/admin/tests")
@AllArgsConstructor
public class EffectTestController {

    private final EffectTests tests;

    /** @param options what is chosen so far, because a choice can have its own cost */
    public record PriceRequest (String effect, String steps, Map<String, String> options) {
    }

    @GetMapping("/photos")
    public ResponseEntity<Response<List<TestPhoto>>> photos () {
        return response(tests.photos(), HttpStatus.OK);
    }

    /** The body is the picture itself. */
    @PostMapping("/photos")
    public ResponseEntity<Response<TestPhoto>> addPhoto (@RequestParam String name, HttpServletRequest request) throws IOException {
        return response(tests.addPhoto(name, request.getInputStream().readAllBytes()), HttpStatus.OK);
    }

    @DeleteMapping("/photos/{id}")
    public ResponseEntity<Response<Boolean>> removePhoto (@PathVariable String id) {
        tests.removePhoto(id);
        return response(true, HttpStatus.OK);
    }

    @GetMapping("/photos/{id}/file")
    public ResponseEntity<Resource> photoFile (@PathVariable String id) {
        return file(tests.photoFile(id));
    }

    @PostMapping("/price")
    public ResponseEntity<Response<Price>> price (@RequestBody PriceRequest request) {
        return response(tests.price(request.effect(), request.steps(), request.options()), HttpStatus.OK);
    }

    /** The same id again starts nothing new. */
    @PostMapping
    public ResponseEntity<Response<View>> start (@RequestBody Wish wish) {
        return response(tests.start(wish), HttpStatus.OK);
    }

    @GetMapping
    public ResponseEntity<Response<List<View>>> list (@RequestParam String effect) {
        return response(tests.list(effect), HttpStatus.OK);
    }

    @GetMapping("/{id}")
    public ResponseEntity<Response<View>> read (@PathVariable String id) {
        return response(tests.read(id), HttpStatus.OK);
    }

    /** @param what result or poster. Answers parts of a file too, because Safari plays videos only then */
    @GetMapping("/{id}/file")
    public ResponseEntity<Resource> file (@PathVariable String id, @RequestParam(defaultValue = "result") String what) {
        return file(tests.file(id, what));
    }

    @PostMapping("/{id}/approve")
    public ResponseEntity<Response<Boolean>> approve (@PathVariable String id) {
        tests.approve(id);
        return response(true, HttpStatus.OK);
    }

    @PostMapping("/{id}/reject")
    public ResponseEntity<Response<Boolean>> reject (@PathVariable String id) {
        tests.reject(id);
        return response(true, HttpStatus.OK);
    }

    /** @param moment start or end, which part of a video the card shows */
    @PostMapping("/{id}/use-as-sample")
    public ResponseEntity<Response<Sample>> useAsSample (@PathVariable String id, @RequestParam(defaultValue = "start") String moment,
                                                         @RequestParam(defaultValue = "false") boolean before) throws IOException {
        if (!moment.equals("start") && !moment.equals("end")) {
            throw new Error(HttpStatus.BAD_REQUEST, "moment must be start or end");
        }
        return response(tests.useAsSample(id, moment.equals("end"), before), HttpStatus.OK);
    }

    private static ResponseEntity<Resource> file (File file) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.type())).body(new ByteArrayResource(file.body()));
    }
}
