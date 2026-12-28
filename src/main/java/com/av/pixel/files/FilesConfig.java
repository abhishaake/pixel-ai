package com.av.pixel.files;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.nio.file.Path;
import java.time.Clock;
import java.util.List;

/** Where files of users go. Off until somebody chooses. */
@Configuration
public class FilesConfig {

    @Bean
    public PrivateFiles privateFiles (S3Client s3Client,
                                      @Value("${files.store:off}") String store,
                                      @Value("${files.folder:}") String folder,
                                      @Value("${files.public-url:http://localhost:8080}") String publicUrl,
                                      @Value("${files.link-key:}") String linkKey,
                                      @Value("${files.bucket:}") String bucket,
                                      @Value("${aws.s3.bucket:}") String oldBucket,
                                      @Value("${content.bucket:}") String contentBucket,
                                      @Value("${aws.region:}") String region,
                                      @Value("${aws.access-key:}") String accessKey,
                                      @Value("${aws.secret-key:}") String secretKey) {
        return switch (store) {
            case "off" -> new NoFiles();
            case "folder" -> new FolderFiles(Path.of(required(folder, "files.folder")), publicUrl, linkKey, Clock.systemUTC());
            case "s3" -> {
                if (List.of(oldBucket, contentBucket).contains(required(bucket, "files.bucket"))) {
                    throw new IllegalArgumentException("files.bucket must not be a bucket that everybody can read");
                }
                yield new S3Files(s3Client, S3Presigner.builder().region(Region.of(region))
                        .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey))).build(), bucket);
            }
            default -> throw new IllegalArgumentException("files.store must be off, folder or s3");
        };
    }

    private static String required (String value, String name) {
        if (StringUtils.isBlank(value)) {
            throw new IllegalArgumentException(name + " must be set");
        }
        return value;
    }
}
