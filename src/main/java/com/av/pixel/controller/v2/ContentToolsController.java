package com.av.pixel.controller.v2;

import com.av.pixel.auth.AdminOnly;
import com.av.pixel.content.ContentDrafts;
import com.av.pixel.content.ContentDrafts.Restored;
import com.av.pixel.content.ContentOverview;
import com.av.pixel.content.ContentOverview.Checked;
import com.av.pixel.content.ContentOverview.Overview;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.ContentRules;
import com.av.pixel.content.MediaService;
import com.av.pixel.content.MediaService.Stored;
import com.av.pixel.content.SampleMaker;
import com.av.pixel.content.SampleMaker.Sample;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.exception.Error;
import com.av.pixel.response.base.Response;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.AllArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

import static com.av.pixel.mapper.ResponseMapper.response;

/** What only the admin page needs for its work on effects, Home and festivals. */
@RestController
@AdminOnly(page = true)
@RequestMapping("/api/v2/admin/content")
@AllArgsConstructor
public class ContentToolsController {

    /** The name of a file holds a hash of what is in it, so it never changes. Private, because it stands behind the sign-in. */
    private static final String FOREVER = "private, max-age=31536000, immutable";

    private final ContentDrafts drafts;
    private final ContentPublisher publisher;
    private final ContentOverview overview;
    private final MediaService media;
    private final SampleMaker samples;

    public record CopyRequest (String id, String title) {
    }

    public record FocusRequest (String name, Integer focus) {
    }

    @PostMapping("/effects/{id}/copy")
    public ResponseEntity<Response<Effect>> copy (@PathVariable String id, @RequestBody CopyRequest request) {
        return response(drafts.copy(id, request.id(), request.title()), HttpStatus.OK);
    }

    /**
     * The body is the file itself: a picture, or a video of at most a minute.
     *
     * @param what   result or before
     * @param moment start or end, which part of a video the card shows
     */
    @PostMapping("/effects/{id}/sample")
    public ResponseEntity<Response<Sample>> sample (@PathVariable String id, @RequestParam(defaultValue = "result") String what,
                                                    @RequestParam(defaultValue = "start") String moment, HttpServletRequest request) throws IOException {
        boolean end = isSecond("moment", moment, "start", "end");
        if (isSecond("what", what, "result", "before")) {
            return response(samples.before(id, request.getInputStream()), HttpStatus.OK);
        }
        return response(samples.result(id, request.getInputStream(), end), HttpStatus.OK);
    }

    private static boolean isSecond (String name, String value, String first, String second) {
        if (!value.equals(first) && !value.equals(second)) {
            throw new Error(HttpStatus.BAD_REQUEST, name + " must be " + first + " or " + second);
        }
        return value.equals(second);
    }

    /** The body is the picture itself. */
    @PostMapping("/pictures")
    public ResponseEntity<Response<MediaAsset>> picture (@RequestParam String name, HttpServletRequest request) throws IOException {
        return response(samples.picture(name, request.getInputStream()), HttpStatus.OK);
    }

    @PostMapping("/media/focus")
    public ResponseEntity<Response<MediaAsset>> focus (@RequestBody FocusRequest request) {
        return response(media.focus(request.name(), request.focus()), HttpStatus.OK);
    }

    /** Answers parts of a file too, because Safari plays videos only then. */
    @GetMapping("/media/file")
    public ResponseEntity<Resource> file (@RequestParam String key, HttpServletResponse response) {
        Stored file = media.read(key);
        if (file == null) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no such file");
        }
        // Not in the ResponseEntity, because AdminPageFilter has set another one already
        response.setHeader(HttpHeaders.CACHE_CONTROL, FOREVER);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.type())).body(new ByteArrayResource(file.body()));
    }

    /** What the app understands, so that the page can draw an editor for each kind of section. */
    @GetMapping("/rules")
    public ResponseEntity<Response<ContentRules.View>> rules () {
        return response(ContentRules.view(), HttpStatus.OK);
    }

    /** @param id only for effects, models and campaigns */
    @GetMapping("/check")
    public ResponseEntity<Response<Checked>> check (@RequestParam String part, @RequestParam(required = false) String id) {
        return response(overview.check(part, id), HttpStatus.OK);
    }

    @GetMapping("/overview")
    public ResponseEntity<Response<Overview>> overview () {
        return response(overview.overview(), HttpStatus.OK);
    }

    /** @param drafts the value from the preview somebody looked at */
    @PostMapping("/drafts/restore")
    public ResponseEntity<Response<Restored>> restore (@RequestParam int version, @RequestParam String drafts) {
        return response(publisher.restoreDrafts(version, drafts), HttpStatus.OK);
    }
}
