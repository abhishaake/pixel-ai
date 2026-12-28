package com.av.pixel.files;

import com.av.pixel.exception.Refusal;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Signing happens on this computer, nothing is sent. */
class S3FilesTest {

    private static final Duration TIME = Duration.ofMinutes(10);

    private final S3Client client = mock(S3Client.class);
    private final S3Files files = new S3Files(client, S3Presigner.builder().region(Region.AP_SOUTH_1)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test"))).build(), "private-bucket");

    @Test
    void lengthAndTypeOfAPhotoAreSigned () {
        PrivateFiles.Upload upload = files.upload("user/up/abc", "image/jpeg", 12345, TIME);
        assertTrue(upload.url().startsWith("https://private-bucket.s3.ap-south-1.amazonaws.com/user/up/abc?"), upload.url());
        assertTrue(upload.url().contains("X-Amz-SignedHeaders=content-length%3Bcontent-type%3Bhost"), upload.url());
        assertTrue(upload.url().contains("X-Amz-Expires=600"), upload.url());
        assertFalse(upload.url().contains("checksum"), "a phone does not send a checksum: " + upload.url());
        assertEquals(Map.of("Content-Type", "image/jpeg"), upload.headers());
    }

    @Test
    void linksEnd () {
        String link = files.link("user/re/abc.mp4", TIME);
        assertTrue(link.contains("X-Amz-Expires=600") && link.contains("X-Amz-SignedHeaders=host"), link);
        assertTrue(files.forEngine("private/ref/dance.mp4", "video/mp4", TIME).startsWith("https://"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void deletesOnlyFilesOfUsers () {
        for (String key : List.of("private/ref/dance.mp4", "content/ios/1/manifest.json", "user/../content/x")) {
            assertThrows(IllegalArgumentException.class, () -> files.delete(key));
            assertThrows(IllegalArgumentException.class, () -> files.put(key, new byte[1], "image/jpeg"));
            assertThrows(IllegalArgumentException.class, () -> files.upload(key, "image/jpeg", 1, TIME));
        }
        verifyNoInteractions(client);
        files.delete("user/ph/a.jpg");
        ArgumentCaptor<Consumer<DeleteObjectRequest.Builder>> sent = ArgumentCaptor.forClass(Consumer.class);
        verify(client).deleteObject(sent.capture());
        DeleteObjectRequest request = DeleteObjectRequest.builder().applyMutation(sent.getValue()).build();
        assertEquals("private-bucket user/ph/a.jpg", request.bucket() + " " + request.key());
        assertEquals(Duration.ofSeconds(40), request.overrideConfiguration().orElseThrow().apiCallTimeout().orElseThrow());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aMissingFileIsNull () {
        when(client.getObjectAsBytes(any(Consumer.class))).thenThrow(NoSuchKeyException.builder().build());
        assertNull(files.get("user/ph/a.jpg"));
    }

    @Test
    void theSettingChooses () {
        assertInstanceOf(S3Files.class, config("s3", "private-bucket"));
        assertInstanceOf(FolderFiles.class, config("folder", ""));
        assertThrows(IllegalArgumentException.class, () -> config("s3", ""));
        assertThrows(IllegalArgumentException.class, () -> config("s3", "public-bucket"), "everybody can read this one");
        assertThrows(IllegalArgumentException.class, () -> config("s3", "content-bucket"), "and this one");
        assertThrows(IllegalArgumentException.class, () -> config("other", ""));
        PrivateFiles off = config("off", "");
        for (Runnable use : List.<Runnable>of(() -> off.get("user/a"), () -> off.put("user/a", new byte[1], "x"), () -> off.delete("user/a"), () -> off.link("user/a", TIME),
                () -> off.forEngine("user/a", "x", TIME), () -> off.upload("user/a", "x", 1, TIME))) {
            Refusal refusal = assertThrows(Refusal.class, use::run);
            assertEquals("503 later", refusal.getStatus().value() + " " + refusal.getData().get("code"));
        }
    }

    private PrivateFiles config (String store, String bucket) {
        return new FilesConfig().privateFiles(client, store, "/tmp/never-written", "http://localhost:8080", "", bucket, "public-bucket", "content-bucket", "ap-south-1", "test", "test");
    }
}
