package com.av.pixel.safety;

import com.av.pixel.safety.SafetyCheck.Face;
import com.av.pixel.safety.SafetyCheck.PhotoFindings;
import com.av.pixel.safety.SafetyCheck.Verdict;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.rekognition.RekognitionClient;
import software.amazon.awssdk.services.rekognition.model.Attribute;
import software.amazon.awssdk.services.rekognition.model.Celebrity;
import software.amazon.awssdk.services.rekognition.model.DetectFacesRequest;
import software.amazon.awssdk.services.rekognition.model.DetectFacesResponse;
import software.amazon.awssdk.services.rekognition.model.DetectModerationLabelsRequest;
import software.amazon.awssdk.services.rekognition.model.DetectModerationLabelsResponse;
import software.amazon.awssdk.services.rekognition.model.FaceDetail;
import software.amazon.awssdk.services.rekognition.model.ModerationLabel;
import software.amazon.awssdk.services.rekognition.model.RecognizeCelebritiesRequest;
import software.amazon.awssdk.services.rekognition.model.RecognizeCelebritiesResponse;
import software.amazon.awssdk.services.rekognition.model.ThrottlingException;

import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** With a stand-in for Amazon, nothing is sent. */
@SuppressWarnings("unchecked")
class AmazonCheckTest {

    private static final byte[] JPEG = {1, 2, 3};

    private final RekognitionClient client = mock(RekognitionClient.class);
    private final AmazonCheck check = new AmazonCheck(client, "Explicit:60", "");

    private void labels (ModerationLabel... labels) {
        when(client.detectModerationLabels(any(Consumer.class))).thenReturn(DetectModerationLabelsResponse.builder().moderationLabels(labels).build());
    }

    private void faces (FaceDetail... faces) {
        when(client.detectFaces(any(Consumer.class))).thenReturn(DetectFacesResponse.builder().faceDetails(faces).build());
    }

    private static ModerationLabel label (String name, String parent, float confidence) {
        return ModerationLabel.builder().name(name).parentName(parent).confidence(confidence).build();
    }

    private static FaceDetail face (int low, int high, float width, float height, float confidence) {
        return FaceDetail.builder().ageRange(age -> age.low(low).high(high)).boundingBox(box -> box.width(width).height(height)).confidence(confidence).build();
    }

    @Test
    void aPhotoGetsLabelsAndAllFaces () {
        labels(label("Swimwear or Underwear", "", 99));
        faces(face(25, 35, 0.5f, 0.5f, 99), face(4, 8, 0.1f, 0.1f, 40));
        PhotoFindings findings = check.photo(JPEG);
        assertEquals(Verdict.FINE, findings.verdict());
        assertEquals(List.of(25, 4), findings.faces().stream().map(Face::youngest).toList(), "a doubtful face can be a child, so it stays");
        assertEquals(35, findings.faces().getFirst().oldest());
        assertEquals(0.25, findings.faces().getFirst().share(), 0.001);

        ArgumentCaptor<Consumer<DetectFacesRequest.Builder>> sent = ArgumentCaptor.forClass(Consumer.class);
        verify(client).detectFaces(sent.capture());
        DetectFacesRequest request = DetectFacesRequest.builder().applyMutation(sent.getValue()).build();
        assertTrue(request.attributes().contains(Attribute.AGE_RANGE));
        assertEquals(Duration.ofSeconds(5), request.overrideConfiguration().orElseThrow().apiCallTimeout().orElseThrow());
    }

    @Test
    void aPictureGetsLabelsOnly () {
        labels();
        assertEquals(Verdict.FINE, check.picture(JPEG, false));
        verify(client, never()).detectFaces(any(Consumer.class));
        ArgumentCaptor<Consumer<DetectModerationLabelsRequest.Builder>> sent = ArgumentCaptor.forClass(Consumer.class);
        verify(client).detectModerationLabels(sent.capture());
        DetectModerationLabelsRequest request = DetectModerationLabelsRequest.builder().applyMutation(sent.getValue()).build();
        assertEquals(60f, request.minConfidence());
        assertTrue(request.overrideConfiguration().orElseThrow().apiCallTimeout().isPresent());
    }

    @Test
    void refusesUnsafePictures () {
        for (ModerationLabel label : List.of(label("Explicit", "", 61), label("Exposed Female Genitalia", "Explicit Nudity", 70), label("Nazi Party", "Hate Symbols", 90),
                label("Self-Harm", "Graphic Violence", 75))) {
            labels(label);
            assertEquals(Verdict.REFUSED, check.picture(JPEG, false), label.name());
            assertEquals(new PhotoFindings(Verdict.REFUSED, List.of()), check.photo(JPEG));
            assertEquals(Verdict.REFUSED, new AmazonCheck(client, "", "").picture(JPEG, false), "an empty setting does not open the door");
        }
        verify(client, never()).detectFaces(any(Consumer.class));
        labels(label("Explicit", "", 59), label("Explosions and Blasts", "Graphic Violence", 99), label("Alcohol", "", 99));
        assertEquals(Verdict.FINE, check.picture(JPEG, false));
    }

    @Test
    void anEffectCanAskForMore () {
        for (ModerationLabel label : List.of(label("Swimwear or Underwear", "", 81), label("Kissing on the Lips", "Intimate", 85), label("Weapons", "Violence", 90),
                label("Rude Gestures", "", 80), label("Non-Explicit Nudity", "", 95), label("Obstructed Intimate Parts", "Non-Explicit Nudity", 88))) {
            labels(label);
            assertEquals(Verdict.FINE, check.picture(JPEG, false), label.name());
            assertEquals(Verdict.REFUSED, check.picture(JPEG, true), label.name());
        }
        labels(label("Swimwear or Underwear", "", 79));
        assertEquals(Verdict.FINE, check.picture(JPEG, true));
        labels(label("Explicit", "", 61));
        assertEquals(Verdict.REFUSED, check.picture(JPEG, true), "the usual list counts too");
        ArgumentCaptor<Consumer<DetectModerationLabelsRequest.Builder>> sent = ArgumentCaptor.forClass(Consumer.class);
        verify(client, org.mockito.Mockito.atLeastOnce()).detectModerationLabels(sent.capture());
        assertEquals(60f, DetectModerationLabelsRequest.builder().applyMutation(sent.getValue()).build().minConfidence());

        AmazonCheck changed = new AmazonCheck(client, "", "Alcohol:50,Weapons:90");
        labels(label("Alcohol", "", 55));
        assertEquals(List.of(Verdict.FINE, Verdict.REFUSED), List.of(changed.picture(JPEG, false), changed.picture(JPEG, true)));
        labels(label("Weapons", "", 85));
        assertEquals(Verdict.FINE, changed.picture(JPEG, true));
    }

    @Test
    void anOutageIsUnknownAndNeverFineOrRefused () {
        when(client.detectModerationLabels(any(Consumer.class))).thenThrow(ThrottlingException.builder().message("slow").build());
        assertEquals(Verdict.UNKNOWN, check.picture(JPEG, false));
        assertEquals(Verdict.UNKNOWN, check.photo(JPEG).verdict());

        AmazonCheck second = new AmazonCheck(client, "", "");
        org.mockito.Mockito.reset(client);
        labels();
        when(client.detectFaces(any(Consumer.class))).thenThrow(SdkClientException.create("no network"));
        assertEquals(Verdict.UNKNOWN, second.photo(JPEG).verdict());
    }

    @Test
    void aFaceWithoutAnAgeIsUnknown () {
        labels();
        faces(FaceDetail.builder().boundingBox(box -> box.width(0.1f).height(0.1f)).build());
        assertEquals(Verdict.UNKNOWN, check.photo(JPEG).verdict());
    }

    private void known (Float confidence) {
        when(client.recognizeCelebrities(any(Consumer.class))).thenReturn(RecognizeCelebritiesResponse.builder()
                .celebrityFaces(Celebrity.builder().name("Somebody").matchConfidence(confidence).build()).build());
    }

    @Test
    void wellKnownPeopleOnlyWhenItIsSure () {
        known(95f);
        assertEquals(Verdict.REFUSED, check.people(JPEG));
        known(94.9f);
        assertEquals(Verdict.FINE, check.people(JPEG));
        known(null);
        assertEquals(Verdict.UNKNOWN, check.people(JPEG));
        when(client.recognizeCelebrities(any(Consumer.class))).thenReturn(RecognizeCelebritiesResponse.builder().build());
        assertEquals(Verdict.FINE, check.people(JPEG));
        when(client.recognizeCelebrities(any(Consumer.class))).thenThrow(SdkClientException.create("no network"));
        assertEquals(Verdict.UNKNOWN, check.people(JPEG));
        ArgumentCaptor<Consumer<RecognizeCelebritiesRequest.Builder>> sent = ArgumentCaptor.forClass(Consumer.class);
        verify(client, org.mockito.Mockito.atLeastOnce()).recognizeCelebrities(sent.capture());
        assertTrue(RecognizeCelebritiesRequest.builder().applyMutation(sent.getValue()).build().overrideConfiguration().orElseThrow().apiCallTimeout().isPresent());
    }

    @Test
    void theSettingChooses () {
        SafetyConfig config = new SafetyConfig();
        assertTrue(config.safetyCheck(client, "amazon", "", "") instanceof AmazonCheck);
        assertTrue(config.safetyCheck(client, "trust", "", "") instanceof TrustCheck);
        assertThrows(IllegalArgumentException.class, () -> config.safetyCheck(client, "none", "", ""));
        assertEquals(1, new TrustCheck().photo(JPEG).faces().size());
        assertTrue(new TrustCheck().photo(JPEG).faces().getFirst().share() < 0.01, "photos of pets and things pass too, see JobRules.A_FACE");
    }
}
