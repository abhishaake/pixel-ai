package com.av.pixel.content.store;

import lombok.AllArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/**
 * Amazon S3. The CDN stands in front of the public bucket. For a missing file S3 only says so when we may also list
 * the bucket, so the server needs s3:ListBucket on it.
 */
@AllArgsConstructor
public class S3ContentStore implements ContentStore {

    static final String FOREVER = "public, max-age=31536000, immutable";
    static final String ONE_MINUTE = "public, max-age=60, stale-if-error=86400";

    private final S3Client s3Client;
    private final String bucket;
    private final String privateBucket;

    @Override
    public void put (String key, byte[] body, String type, boolean forever) {
        s3Client.putObject(request -> request.bucket(bucket).key(key).contentType(type)
                .cacheControl(forever ? FOREVER : ONE_MINUTE), RequestBody.fromBytes(body));
    }

    @Override
    public void putPrivate (String key, byte[] body, String type) {
        if (StringUtils.isBlank(privateBucket)) {
            throw new IllegalStateException("No private bucket is set for the content");
        }
        s3Client.putObject(request -> request.bucket(privateBucket).key(key).contentType(type), RequestBody.fromBytes(body));
    }

    @Override
    public boolean has (String key) {
        return has(bucket, key);
    }

    @Override
    public boolean hasPrivate (String key) {
        return StringUtils.isNotBlank(privateBucket) && has(privateBucket, key);
    }

    private boolean has (String from, String key) {
        try {
            s3Client.headObject(request -> request.bucket(from).key(key));
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        }
    }

    @Override
    public byte[] get (String key) {
        try {
            return s3Client.getObjectAsBytes(request -> request.bucket(bucket).key(key)).asByteArray();
        } catch (NoSuchKeyException e) {
            return null;
        }
    }
}
