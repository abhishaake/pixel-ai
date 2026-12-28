package com.av.pixel.controller.v2;

import com.av.pixel.accounts.Consent;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.auth.Authenticated;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.photos.PhotoService;
import com.av.pixel.photos.PhotoService.Start;
import com.av.pixel.response.base.Response;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static com.av.pixel.mapper.ResponseMapper.response;

/** A photo goes from the phone straight to the storage. Afterwards the phone asks here whether it can be used. */
@RestController
@RequestMapping("/api/v2/photos")
@AllArgsConstructor
public class PhotoController {

    private final PhotoService photoService;
    private final Consent consent;
    private final StoppedUsers stopped;

    public record NewPhoto (Integer bytes, String type) {
    }

    /** @param headers the phone has to send exactly these along with the file */
    public record Started (String id, String url, Map<String, String> headers, int seconds) {
    }

    public record Checked (String id, String state) {
    }

    @PostMapping
    @Authenticated
    public ResponseEntity<Response<Started>> start (UserDTO userDTO, @RequestBody NewPhoto photo) {
        consent.require(userDTO.getCode());
        stopped.require(userDTO.getCode());
        Start start = photoService.start(userDTO.getCode(), photo.bytes() == null ? 0 : photo.bytes(), photo.type());
        return response(new Started(start.id(), start.upload().url(), start.upload().headers(), start.seconds()), HttpStatus.OK);
    }

    @PostMapping("/{id}/done")
    @Authenticated
    public ResponseEntity<Response<Checked>> done (UserDTO userDTO, @PathVariable String id) {
        consent.require(userDTO.getCode());
        return response(new Checked(photoService.done(userDTO.getCode(), id).getId(), "fine"), HttpStatus.OK);
    }
}
