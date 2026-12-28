package com.av.pixel.content;

import com.av.pixel.content.store.ContentStore;
import com.av.pixel.content.store.FolderContentStore;
import com.av.pixel.content.store.S3ContentStore;
import com.av.pixel.exception.Error;
import lombok.Getter;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;

import java.nio.file.Path;
import java.util.Set;

/** Off until somebody chooses where files go, so nothing can be published by accident. */
@Component
@Getter
public class ContentConfig {

    public static final String LIVE = "live";
    public static final String TEST = "test";

    /** The meaning of the files. An app that needs another meaning gets another number and its own folder. */
    public static final int CONTRACT = 1;

    private final String channel;
    private final ContentStore store;

    @Autowired
    public ContentConfig (S3Client s3Client,
                          @Value("${content.store:off}") String storeName,
                          @Value("${content.channel:test}") String channel,
                          @Value("${content.folder:}") String folder,
                          @Value("${content.bucket:}") String bucket,
                          @Value("${content.private-bucket:}") String privateBucket) {
        this(channel, switch (storeName) {
            case "off" -> null;
            case "folder" -> new FolderContentStore(Path.of(required(folder, "content.folder")));
            case "s3" -> new S3ContentStore(s3Client, required(bucket, "content.bucket"), privateBucket);
            default -> throw new IllegalArgumentException("content.store must be off, folder or s3");
        });
    }

    ContentConfig (String channel, ContentStore store) {
        if (!Set.of(LIVE, TEST).contains(channel)) {
            throw new IllegalArgumentException("content.channel must be test or live");
        }
        this.channel = channel;
        this.store = store;
    }

    public boolean isOn () {
        return store != null;
    }

    public boolean isLive () {
        return LIVE.equals(channel);
    }

    public ContentStore store () {
        if (store == null) {
            throw new Error(HttpStatus.SERVICE_UNAVAILABLE, "Content publishing is switched off on this server");
        }
        return store;
    }

    /** Folder of the JSON files. Test and live never share one. */
    public String folder () {
        return (isLive() ? "content" : "content-test") + "/ios/" + CONTRACT + "/";
    }

    private static String required (String value, String name) {
        if (StringUtils.isBlank(value)) {
            throw new IllegalArgumentException(name + " must be set");
        }
        return value;
    }
}
