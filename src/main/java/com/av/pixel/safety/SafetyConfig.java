package com.av.pixel.safety;

import com.av.pixel.safety.IdeaCheck.Answer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.services.rekognition.RekognitionClient;

@Configuration
@Slf4j
public class SafetyConfig {

    @Bean
    public SafetyCheck safetyCheck (RekognitionClient client,
                                    @Value("${safety.check:amazon}") String name,
                                    @Value("${moderation.blocked-labels:}") String blockedLabels,
                                    @Value("${moderation.strict-labels:}") String strictLabels) {
        return switch (name) {
            case "amazon" -> new AmazonCheck(client, blockedLabels, strictLabels);
            case "trust" -> {
                log.warn("Pictures are NOT checked on this server. Only for development");
                yield new TrustCheck();
            }
            default -> throw new IllegalArgumentException("safety.check must be amazon or trust");
        };
    }

    /** The region is not aws.region: Amazon knows unsafe words only in a few places. */
    @Bean
    public IdeaCheck ideaCheck (@Value("${safety.check:amazon}") String name,
                                @Value("${safety.words.region:us-east-1}") String region,
                                @Value("${aws.ses.access-key-id}") String accessKey,
                                @Value("${aws.ses.secret-access-key}") String secretKey) {
        return "trust".equals(name) ? words -> TextCheck.isFine(words) ? Answer.FINE : Answer.UNSAFE
                : new AmazonWords(AwsBasicCredentials.create(accessKey, secretKey), region);
    }
}
