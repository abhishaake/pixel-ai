package com.av.pixel.files;

import lombok.AllArgsConstructor;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.core.exception.RetryableException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;

/**
 * A private Amazon S3 bucket. The server needs s3:ListBucket on it, or a missing file looks like a forbidden one. The
 * bucket must not keep old versions, or deleted photos would stay. Videos are large, so nothing here copies them once more.
 */
@AllArgsConstructor
class S3Files implements PrivateFiles {

    private static final AwsRequestOverrideConfiguration IN_TIME = AwsRequestOverrideConfiguration.builder()
            .apiCallTimeout(Duration.ofSeconds(40)).build();

    private final S3Client s3Client;
    private final S3Presigner presigner;
    private final String bucket;

    @Override
    public void put (String key, byte[] body, String type) {
        String name = FileKeys.ofUser(key);
        s3Client.putObject(request -> request.bucket(bucket).key(name).contentType(type).overrideConfiguration(IN_TIME),
                RequestBody.fromContentProvider(() -> new ByteArrayInputStream(body), body.length, type));
    }

    @Override
    public byte[] get (String key) {
        String name = FileKeys.safe(key);
        try {
            return s3Client.getObject(request -> request.bucket(bucket).key(name).overrideConfiguration(IN_TIME), S3Files::read);
        } catch (NoSuchKeyException e) {
            return null;
        }
    }

    private static byte[] read (GetObjectResponse head, AbortableInputStream in) {
        try {
            byte[] body = new byte[Math.toIntExact(head.contentLength())];
            if (in.readNBytes(body, 0, body.length) < body.length) {
                throw new IOException("ended too early");
            }
            return body;
        } catch (IOException e) {
            // As the methods of Amazon do it, so that it is read once more
            throw RetryableException.create("The file could not be read", e);
        }
    }

    @Override
    public void delete (String key) {
        String name = FileKeys.ofUser(key);
        s3Client.deleteObject(request -> request.bucket(bucket).key(name).overrideConfiguration(IN_TIME));
    }

    @Override
    public String link (String key, Duration lasts) {
        String name = FileKeys.safe(key);
        return presigner.presignGetObject(sign -> sign.signatureDuration(lasts).getObjectRequest(request -> request.bucket(bucket).key(name)))
                .url().toString();
    }

    @Override
    public String forEngine (String key, String type, Duration lasts) {
        return link(key, lasts);
    }

    /** Amazon refuses any other length or type, because both are part of the signature. */
    @Override
    public Upload upload (String key, String type, int bytes, Duration lasts) {
        String name = FileKeys.ofUser(key);
        var signed = presigner.presignPutObject(sign -> sign.signatureDuration(lasts)
                .putObjectRequest(request -> request.bucket(bucket).key(name).contentType(type).contentLength((long) bytes)));
        return new Upload(signed.url().toString(), Map.of("Content-Type", type));
    }
}
