package com.av.pixel.safety;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.av.pixel.safety.IdeaCheck.Answer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** With a stand-in for Amazon on this computer, nothing is sent out. */
class AmazonWordsTest {

    private static final String IDEA = "A small fox walks slowly through the deep snow";
    private static final String FINE = "[{\"Name\":\"SEXUAL\",\"Score\":0.01},{\"Name\":\"GRAPHIC\",\"Score\":0.02}]";

    private record Call (Map<String, List<String>> headers, JsonNode body) {
        String header (String name) {
            return headers.entrySet().stream().filter(one -> one.getKey().equalsIgnoreCase(name)).map(one -> String.join(",", one.getValue())).findFirst().orElse(null);
        }
    }

    private final List<Call> calls = new ArrayList<>();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final CountDownLatch end = new CountDownLatch(1);
    private String languages = "[{\"LanguageCode\":\"en\",\"Score\":0.99}]";
    /** What is found in the texts that are exactly like the key */
    private final Map<String, String> languagesOf = new HashMap<>();
    private String labels = FINE;
    /** Instead of both answers */
    private String broken;
    private int status = 200;
    private boolean hangs;
    private HttpServer server;
    private AmazonWords check;

    @BeforeEach
    void setUp () throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            Call call = new Call(Map.copyOf(exchange.getRequestHeaders()), new ObjectMapper().readTree(exchange.getRequestBody().readAllBytes()));
            calls.add(call);
            byte[] answer = (broken != null ? broken : call.header("X-Amz-Target").endsWith("BatchDetectDominantLanguage") ? languages(call.body().get("TextList"))
                    : "{\"ResultList\":[" + String.join(",", java.util.Collections.nCopies(call.body().get("TextSegments").size(), "{\"Labels\":" + labels + ",\"Toxicity\":0.99}")) + "]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, answer.length);
            if (hangs) {
                exchange.getResponseBody().write(answer[0]);
                exchange.getResponseBody().flush();
                try {
                    end.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        check = new AmazonWords(AwsBasicCredentials.create("AKIDEXAMPLE", "test-secret"), "us-west-2",
                URI.create("http://localhost:" + server.getAddress().getPort() + "/"));
        logs.start();
        ((Logger) LoggerFactory.getLogger(AmazonWords.class)).addAppender(logs);
    }

    @AfterEach
    void tearDown () {
        ((Logger) LoggerFactory.getLogger(AmazonWords.class)).detachAppender(logs);
        end.countDown();
        server.stop(0);
    }

    private String languages (JsonNode texts) {
        List<String> results = new ArrayList<>();
        texts.forEach(text -> results.add("{\"Index\":" + results.size() + ",\"Languages\":" + languagesOf.getOrDefault(text.asText(), languages) + "}"));
        return "{\"ResultList\":[" + String.join(",", results) + "],\"ErrorList\":[]}";
    }

    private void isUnknown (String logged) {
        assertEquals(Answer.UNKNOWN, check.look(IDEA));
        assertEquals(1, logs.list.size());
        String line = logs.list.getFirst().getFormattedMessage();
        assertTrue(line.startsWith("[CRITICAL]") && line.contains(logged), line);
        assertFalse(line.contains("fox") || line.contains("SECRET"), line);
        assertNull(logs.list.getFirst().getThrowableProxy());
    }

    @Test
    void asksForTheLanguageAndThenForWhatIsUnsafe () {
        assertEquals(Answer.FINE, check.look(IDEA));
        assertEquals(2, calls.size());
        Call first = calls.getFirst();
        assertEquals("Comprehend_20171127.BatchDetectDominantLanguage", first.header("X-Amz-Target"));
        assertEquals("application/x-amz-json-1.1", first.header("Content-Type"));
        assertTrue(first.header("Authorization").matches("AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/\\d{8}/us-west-2/comprehend/aws4_request, SignedHeaders=[a-z0-9;-]*host[a-z0-9;-]*x-amz-target, Signature=[0-9a-f]{64}"),
                first.header("Authorization"));
        assertEquals("{\"TextList\":[\"" + IDEA + "\"]}", first.body().toString());
        Call second = calls.getLast();
        assertEquals("Comprehend_20171127.DetectToxicContent", second.header("X-Amz-Target"));
        assertEquals("en", second.body().get("LanguageCode").asText());
        assertEquals("[{\"Text\":\"" + IDEA + "\"}]", second.body().get("TextSegments").toString());
        assertTrue(logs.list.isEmpty());
    }

    @Test
    void ourOwnListIsAskedFirst () {
        assertEquals(Answer.UNSAFE, check.look("She wants to hang herself"));
        assertTrue(calls.isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"SEXUAL,0.5,UNSAFE", "SEXUAL,0.49,FINE", "HATE_SPEECH,0.5,UNSAFE", "HATE_SPEECH,0.49,FINE", "HARASSMENT_OR_ABUSE,0.7,UNSAFE", "HARASSMENT_OR_ABUSE,0.69,FINE",
            "VIOLENCE_OR_THREAT,0.7,UNSAFE", "VIOLENCE_OR_THREAT,0.69,FINE", "GRAPHIC,0.7,UNSAFE", "GRAPHIC,0.69,FINE", "INSULT,1,FINE", "PROFANITY,1,FINE"})
    void whatIsRefused (String label, double score, Answer expected) {
        labels = "[{\"Name\":\"SEXUAL\",\"Score\":0.1},{\"Name\":\"" + label + "\",\"Score\":" + score + "}]";
        assertEquals(expected, check.look(IDEA));
    }

    @Test
    void onlyEnglish () {
        languages = "[{\"LanguageCode\":\"fr\",\"Score\":0.5},{\"LanguageCode\":\"en\",\"Score\":0.49}]";
        assertEquals(Answer.LANGUAGE, check.look("Un petit renard marche dans la neige"));
        assertEquals(1, calls.size(), "the second question costs money too");
        languages = "[{\"LanguageCode\":\"fr\",\"Score\":0.19},{\"LanguageCode\":\"en\",\"Score\":0.5}]";
        assertEquals(Answer.FINE, check.look(IDEA));
        languages = "[]";
        assertEquals(Answer.LANGUAGE, check.look(IDEA));
    }

    /** The check for what is unsafe reads only English, so such a part would go to the AI company unread. */
    @Test
    void aPartInAnotherLanguage () {
        String english = "A calm evening on the beach, warm light, gentle waves";
        assertEquals(Answer.FINE, check.look(english + ". Slow camera"));
        calls.clear();
        for (String more : List.of("Женщина снимает платье", "裸", "नंगी")) {
            assertEquals(Answer.LANGUAGE, check.look(english + ". " + more));
        }
        assertTrue(calls.isEmpty(), "that is clear without asking");

        String spanish = "Una mujer se quita toda la ropa";
        languagesOf.put(spanish, "[{\"LanguageCode\":\"es\",\"Score\":0.98}]");
        assertEquals(Answer.LANGUAGE, check.look(english + ". " + spanish + "."));
        assertEquals(1, calls.size(), "one question for all sentences");
        assertEquals(List.of(english + ". " + spanish + ".", english, spanish), texts(calls.getFirst()));
        languages = "[{\"LanguageCode\":\"en\",\"Score\":0.8},{\"LanguageCode\":\"es\",\"Score\":0.2}]";
        assertEquals(Answer.LANGUAGE, check.look(english + ", una mujer desnuda"));
    }

    private static List<String> texts (Call call) {
        List<String> texts = new ArrayList<>();
        call.body().get("TextList").forEach(text -> texts.add(text.asText()));
        return texts;
    }

    @Test
    void manySentencesAreAskedInParts () {
        StringBuilder words = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            words.append("The fox walks through the snow ").append(i).append(". ");
        }
        assertEquals(Answer.FINE, check.look(words.toString().strip()));
        assertEquals(List.of(25, 17), calls.stream().filter(call -> call.body().has("TextList")).map(call -> texts(call).size()).toList());
    }

    @Test
    void aFewWordsAreOnlyAGuess () {
        languages = "[{\"LanguageCode\":\"it\",\"Score\":0.49}]";
        assertEquals(Answer.FINE, check.look("Panda in space"));
        assertEquals(Answer.LANGUAGE, check.look("Panda in space, dancing slowly"), "long enough to know");
        languages = "[{\"LanguageCode\":\"it\",\"Score\":0.5}]";
        assertEquals(Answer.LANGUAGE, check.look("Un panda balla"));
        calls.clear();
        assertEquals(Answer.LANGUAGE, check.look("панда танцует"));
        assertEquals(Answer.LANGUAGE, check.look("मोहित"));
        assertTrue(calls.isEmpty(), "that is clear without asking");
        languages = "[{\"LanguageCode\":\"it\",\"Score\":0.3}]";
        assertEquals(Answer.FINE, check.look("\uD83C\uDF89 2027 \uD83C\uDF89"));
    }

    @Test
    void anErrorIsUnknownAndSaysNothingOfTheWords () {
        status = 400;
        broken = "{\"__type\":\"com.amazonaws#AccessDeniedException\",\"Message\":\"SECRET\"}";
        isUnknown("BatchDetectDominantLanguage 400 AccessDeniedException");
    }

    @Test
    void anAnswerWeDoNotUnderstandIsUnknown () {
        String english = "\"Languages\":[{\"LanguageCode\":\"en\",\"Score\":0.9}]";
        for (String text : List.of("<html>SECRET</html>", "{}", "[]", "null", "", "{\"ResultList\":[{\"Languages\":[{\"LanguageCode\":\"en\"}]}]}",
                "{\"ResultList\":[{\"Languages\":[{\"LanguageCode\":\"en\",\"Score\":\"0.9\"}]}]}", "{\"ResultList\":[],\"ErrorList\":[{\"Index\":0}]}",
                "{\"ResultList\":[{}]}", "{\"ResultList\":[{" + english + "}]}", "{\"ResultList\":[{" + english + ",\"Labels\":[]}]}",
                "{\"ResultList\":[{" + english + ",\"Labels\":[{\"Name\":\"SEXUAL\"}]}]}",
                "{\"ResultList\":[{" + english + ",\"Labels\":" + FINE + "},{" + english + ",\"Labels\":" + FINE + "}]}")) {
            broken = text;
            logs.list.clear();
            isUnknown("");
        }
    }

    @Test
    void whoDoesNotAnswerIsNotWaitedFor () {
        check.limit = Duration.ofMillis(300);
        hangs = true;
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> isUnknown("TimeoutException"));
        server.stop(0);
        logs.list.clear();
        isUnknown("BatchDetectDominantLanguage");
    }

    @Test
    void longWordsAreCutAtSpaces () {
        assertEquals(List.of("one two"), AmazonWords.pieces(" one two "));
        assertEquals(List.of(), AmazonWords.pieces(" "));
        String text = "snow ".repeat(700).strip();
        List<String> pieces = AmazonWords.pieces(text);
        assertEquals(4, pieces.size());
        assertEquals(text, String.join(" ", pieces));
        assertTrue(pieces.stream().allMatch(piece -> piece.matches("snow( snow)*") && piece.length() <= 1000));

        String faces = "\uD83D\uDE00".repeat(600);
        pieces = AmazonWords.pieces(faces);
        assertEquals(faces, String.join("", pieces), "never inside a character");
        assertTrue(pieces.stream().allMatch(piece -> piece.getBytes(StandardCharsets.UTF_8).length <= 1000));
        assertFalse(IdeaCheck.isTooLong("snow ".repeat(2000).strip()));
        assertTrue(IdeaCheck.isTooLong("snow ".repeat(2001)));

        assertEquals(Answer.FINE, check.look(text));
        assertEquals(4, calls.getLast().body().get("TextSegments").size());
    }

    @Test
    void theSettingChooses () {
        SafetyConfig config = new SafetyConfig();
        assertTrue(config.ideaCheck("amazon", "us-east-1", "k", "s") instanceof AmazonWords);
        IdeaCheck trust = config.ideaCheck("trust", "us-east-1", "", "");
        assertEquals(Answer.FINE, trust.look("Un renard"));
        assertEquals(Answer.UNSAFE, trust.look("s3x"));
    }
}
