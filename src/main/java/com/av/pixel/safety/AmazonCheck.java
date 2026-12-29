package com.av.pixel.safety;

import com.av.pixel.service.ModerationPolicy;
import com.av.pixel.service.ModerationPolicy.DetectedLabel;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.rekognition.RekognitionClient;
import software.amazon.awssdk.services.rekognition.model.Attribute;
import software.amazon.awssdk.services.rekognition.model.BoundingBox;
import software.amazon.awssdk.services.rekognition.model.FaceDetail;
import software.amazon.awssdk.services.rekognition.model.Image;

import java.time.Duration;
import java.util.List;

/** Amazon Rekognition. It always looks: the switches of the old uploads do not count here. */
@Slf4j
class AmazonCheck implements SafetyCheck {

    /** Always refused. The setting moderation.blocked-labels can add to this and change the numbers. */
    private static final String ALWAYS = "Explicit:60,Explicit Nudity:60,Explicit Sexual Activity:60,Sex Toys:60,"
            + "Hate Symbols:80,Self-Harm:70,Death and Emaciation:85,Blood & Gore:90";

    /** Refused only for effects with the check "strict". The setting moderation.strict-labels can add to this and change the numbers. */
    private static final String STRICT = "Non-Explicit Nudity:80,Obstructed Intimate Parts:80,Swimwear or Underwear:80,Kissing on the Lips:80,"
            + "Weapons:80,Rude Gestures:80";

    /** Many people look a little like somebody who is well known. */
    private static final float SURELY_KNOWN = 95;

    private static final AwsRequestOverrideConfiguration IN_TIME = AwsRequestOverrideConfiguration.builder()
            .apiCallTimeout(Duration.ofSeconds(5)).build();

    private final RekognitionClient client;
    private final ModerationPolicy policy;
    private final ModerationPolicy strictPolicy;

    AmazonCheck (RekognitionClient client, String blockedLabels, String strictLabels) {
        this.client = client;
        this.policy = new ModerationPolicy(ALWAYS + "," + (blockedLabels == null ? "" : blockedLabels));
        this.strictPolicy = new ModerationPolicy(STRICT + "," + (strictLabels == null ? "" : strictLabels));
    }

    @Override
    public PhotoFindings photo (byte[] jpeg) {
        Verdict verdict = picture(jpeg, false);
        if (verdict != Verdict.FINE) {
            return new PhotoFindings(verdict, List.of());
        }
        try {
            List<Face> faces = client.detectFaces(request -> request.image(image(jpeg)).attributes(Attribute.DEFAULT, Attribute.AGE_RANGE)
                    .overrideConfiguration(IN_TIME)).faceDetails().stream().map(AmazonCheck::face).toList();
            return new PhotoFindings(Verdict.FINE, faces);
        } catch (RuntimeException e) {
            return new PhotoFindings(failed(e), List.of());
        }
    }

    @Override
    public Verdict picture (byte[] jpeg, boolean strict) {
        double lowest = strict ? Math.min(policy.lowestThreshold(), strictPolicy.lowestThreshold()) : policy.lowestThreshold();
        try {
            List<DetectedLabel> labels = client.detectModerationLabels(request -> request.image(image(jpeg))
                            .minConfidence((float) lowest).overrideConfiguration(IN_TIME)).moderationLabels().stream()
                    .map(label -> new DetectedLabel(label.name(), label.parentName(), label.confidence())).toList();
            return policy.firstBlocked(labels).isPresent() || strict && strictPolicy.firstBlocked(labels).isPresent() ? Verdict.REFUSED : Verdict.FINE;
        } catch (RuntimeException e) {
            return failed(e);
        }
    }

    @Override
    public Verdict people (byte[] jpeg) {
        try {
            return client.recognizeCelebrities(request -> request.image(image(jpeg)).overrideConfiguration(IN_TIME)).celebrityFaces().stream()
                    .anyMatch(person -> person.matchConfidence() >= SURELY_KNOWN) ? Verdict.REFUSED : Verdict.FINE;
        } catch (RuntimeException e) {
            return failed(e);
        }
    }

    @Override
    public Verdict words (String words) {
        return TextCheck.isFine(words) ? Verdict.FINE : Verdict.REFUSED;
    }

    /** Every face counts, also a doubtful one: it can be a child. A face without an age makes the whole answer useless. */
    private static Face face (FaceDetail face) {
        BoundingBox box = face.boundingBox();
        double share = box == null ? 0 : (double) box.width() * box.height();
        return new Face(face.ageRange().low(), face.ageRange().high(), Math.clamp(share, 0, 1));
    }

    private static Image image (byte[] jpeg) {
        return Image.builder().bytes(SdkBytes.fromByteArray(jpeg)).build();
    }

    private static Verdict failed (RuntimeException e) {
        log.error("[CRITICAL] Amazon could not check a picture: {}",
                e instanceof AwsServiceException amazon && amazon.awsErrorDetails() != null ? amazon.awsErrorDetails().errorCode() : e.getClass().getSimpleName());
        return Verdict.UNKNOWN;
    }
}
