package com.av.pixel.controller.v2;

import com.av.pixel.auth.AdminOnly;
import com.av.pixel.auth.admin.AdminCaller;
import com.av.pixel.content.Content;
import com.av.pixel.content.ContentDrafts;
import com.av.pixel.content.ContentDrafts.Saved;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.ContentPublisher.Preview;
import com.av.pixel.content.ContentPublisher.Published;
import com.av.pixel.content.ContentState;
import com.av.pixel.content.ContentVersion;
import com.av.pixel.content.MediaService;
import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.exception.Error;
import com.av.pixel.response.base.Response;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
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

import java.io.IOException;
import java.util.List;

import static com.av.pixel.mapper.ResponseMapper.response;

/**
 * Effects, Home and festivals, for the admin page and for scripts. Phones never use these: they read the published files.
 * More for the page is in {@link ContentToolsController}.
 */
@RestController
@AdminOnly(page = true)
@RequestMapping("/api/v2/admin/content")
@AllArgsConstructor
public class ContentAdminController {

    private final ContentDrafts drafts;
    private final ContentPublisher publisher;
    private final MediaService mediaService;

    public record Status (ContentState state, List<ContentVersion> versions) {
    }

    @GetMapping("/drafts")
    public ResponseEntity<Response<Content>> readDrafts () {
        return response(drafts.read(), HttpStatus.OK);
    }

    @PutMapping("/drafts")
    public ResponseEntity<Response<Saved>> saveDrafts (@RequestBody JsonNode parts) {
        return response(drafts.save(parts, AdminCaller.isKey()), HttpStatus.OK);
    }

    @DeleteMapping("/drafts/{part}/{id}")
    public ResponseEntity<Response<Boolean>> removeDraft (@PathVariable String part, @PathVariable String id) {
        drafts.remove(part, id);
        return response(true, HttpStatus.OK);
    }

    /** Only for scripts. The page approves a test, so that somebody really saw a result. */
    @AdminOnly
    @PostMapping("/effects/{id}/approve")
    public ResponseEntity<Response<Boolean>> approve (@PathVariable String id, @RequestParam String recipe) {
        drafts.approve(id, recipe);
        return response(true, HttpStatus.OK);
    }

    /** The body is the file itself. */
    @PutMapping("/media")
    public ResponseEntity<Response<MediaAsset>> upload (@RequestParam String name, @RequestParam(required = false) String blur,
                                                        @RequestParam(required = false) Integer focus, HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(MediaService.LARGEST_PRIVATE + 1);
        if (body.length > MediaService.LARGEST_PRIVATE) {
            throw new Error(HttpStatus.PAYLOAD_TOO_LARGE, "The file is too large");
        }
        return response(mediaService.save(name, body, blur, focus), HttpStatus.OK);
    }

    /** What would be published, what would change and what is wrong. */
    @GetMapping("/preview")
    public ResponseEntity<Response<Preview>> preview () {
        return response(publisher.preview(), HttpStatus.OK);
    }

    @PostMapping("/publish")
    public ResponseEntity<Response<Published>> publish (@RequestParam String drafts, @RequestParam(defaultValue = "") String note) {
        return response(publisher.publish(drafts, note), HttpStatus.OK);
    }

    @PostMapping("/go-back")
    public ResponseEntity<Response<Published>> goBack (@RequestParam int from, @RequestParam(required = false) Integer to) {
        return response(publisher.goBack(from, to), HttpStatus.OK);
    }

    /** part is effects or models */
    @PostMapping("/{part}/{id}/switch")
    public ResponseEntity<Response<Published>> turn (@PathVariable String part, @PathVariable String id, @RequestParam boolean on) {
        return response(publisher.turn(part, id, on), HttpStatus.OK);
    }

    @GetMapping("/status")
    public ResponseEntity<Response<Status>> status () {
        return response(new Status(publisher.state(), publisher.versions()), HttpStatus.OK);
    }
}
