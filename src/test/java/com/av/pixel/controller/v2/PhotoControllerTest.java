package com.av.pixel.controller.v2;

import com.av.pixel.accounts.Consent;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.exception.Refusal;
import com.av.pixel.files.PrivateFiles.Upload;
import com.av.pixel.photos.Photo;
import com.av.pixel.photos.PhotoService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PhotoControllerTest {

    private final PhotoService photos = mock(PhotoService.class);
    private final Consent consent = mock(Consent.class);
    private final StoppedUsers stopped = mock(StoppedUsers.class);
    private final PhotoController controller = new PhotoController(photos, consent, stopped);
    private final UserDTO anna = new UserDTO().setCode("anna");

    private static void assertNeedsConsent (Runnable work) {
        Refusal refusal = assertThrows(Refusal.class, work::run);
        assertEquals("403 {code=consent, version=2}", refusal.getStatus().value() + " " + refusal.getData());
    }

    @Test
    void nothingWithoutTheCurrentPermission () {
        doThrow(new Refusal(HttpStatus.FORBIDDEN, "consent", "no").with("version", 2)).when(consent).require("anna");
        assertNeedsConsent(() -> controller.start(anna, new PhotoController.NewPhoto(100, "image/jpeg")));
        assertNeedsConsent(() -> controller.done(anna, "p1"));
        verifyNoInteractions(photos);
    }

    /** What was sent before may still be asked for. */
    @Test
    void whoIsStoppedSendsNoNewPhoto () {
        doThrow(new Refusal(HttpStatus.FORBIDDEN, "stopped", "no")).when(stopped).require("anna");
        assertEquals("{code=stopped}", assertThrows(Refusal.class, () -> controller.start(anna, new PhotoController.NewPhoto(100, "image/jpeg"))).getData().toString());
        verifyNoInteractions(photos);
    }

    @Test
    void answersWhatTheAppExpects () throws Exception {
        when(photos.start("anna", 100, "image/jpeg")).thenReturn(new PhotoService.Start("p1", new Upload("https://x/y", Map.of("Content-Type", "image/jpeg")), 600));
        when(photos.done("anna", "p1")).thenReturn(new Photo().setId("p1").setUserCode("anna").setKey("user/ph/a.jpg"));
        ObjectMapper json = new ObjectMapper();
        assertEquals(json.readTree("{\"id\":\"p1\",\"url\":\"https://x/y\",\"headers\":{\"Content-Type\":\"image/jpeg\"},\"seconds\":600}"),
                json.valueToTree(controller.start(anna, json.readValue("{\"bytes\":100,\"type\":\"image/jpeg\"}", PhotoController.NewPhoto.class)).getBody()).get("data"));
        assertEquals(json.readTree("{\"id\":\"p1\",\"state\":\"fine\"}"), json.valueToTree(controller.done(anna, "p1").getBody()).get("data"));
        when(photos.start("anna", 0, null)).thenReturn(new PhotoService.Start("p2", new Upload("https://x/z", Map.of()), 600));
        controller.start(anna, new PhotoController.NewPhoto(null, null));
        verify(photos).start("anna", 0, null);
    }
}
