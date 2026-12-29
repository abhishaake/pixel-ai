package com.av.pixel.controller.v2;

import com.av.pixel.auth.OpenToAll;
import com.av.pixel.files.FolderFiles;
import com.av.pixel.files.FolderFiles.Permit;
import com.av.pixel.files.PrivateFiles;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AllArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

/** Plays the part of Amazon S3 during development. With any other store these addresses do not exist. */
@RestController
@RequestMapping("/api/v2/files")
@AllArgsConstructor
public class FileController {

    private final PrivateFiles files;

    /** Answers parts of a file too, because the iPhone plays videos only then. */
    @OpenToAll(reason = "the signed token names one file and ends by itself, folder store only", needsDatabase = false)
    @GetMapping("/{token}")
    public ResponseEntity<Resource> read (@PathVariable String token) {
        Permit permit = permit(token, FolderFiles.READ);
        byte[] body = permit == null ? null : files.get(permit.key());
        if (body == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(permit.type())).header("Cache-Control", "private, no-store")
                .header("X-Content-Type-Options", "nosniff").body(new ByteArrayResource(body));
    }

    @OpenToAll(reason = "the signed token allows one file of one size and type and ends by itself, folder store only", needsDatabase = false)
    @PutMapping("/{token}")
    public ResponseEntity<Void> write (@PathVariable String token, HttpServletRequest request) throws IOException {
        Permit permit = permit(token, FolderFiles.WRITE);
        if (permit == null) {
            return ResponseEntity.notFound().build();
        }
        byte[] body = request.getInputStream().readNBytes(permit.bytes() + 1);
        if (body.length != permit.bytes() || !permit.type().equals(request.getContentType())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        files.put(permit.key(), body, permit.type());
        return ResponseEntity.ok().build();
    }

    private Permit permit (String token, String method) {
        return files instanceof FolderFiles folder ? folder.permit(token, method) : null;
    }
}
