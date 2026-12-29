package com.av.pixel.safety;

import com.av.pixel.content.ContentJson;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Our own list of words first, then Amazon Comprehend. It is called without its library, only with the signer that the
 * other Amazon libraries bring along.
 */
@Slf4j
class AmazonWords implements IdeaCheck {

    /** Amazon knows unsafe words only here. */
    static final Set<String> REGIONS = Set.of("us-east-1", "us-west-2", "eu-west-1", "ap-southeast-2");

    static final int MOST_PIECES = 10;
    private static final int PIECE_BYTES = 1000;

    /** Refused from this number on. Insults and swear words do not count. Amazon has nothing for self-harm, TextCheck finds that. */
    private static final Map<String, Double> LIMITS = Map.of("SEXUAL", 0.5, "HATE_SPEECH", 0.5,
            "HARASSMENT_OR_ABUSE", 0.7, "VIOLENCE_OR_THREAT", 0.7, "GRAPHIC", 0.7);

    private static final double ENGLISH = 0.5;
    /** From this number on, a part of the text is in another language. */
    private static final double SOME_OTHER = 0.2;
    /** With fewer letters the language is only a guess. */
    private static final int ENOUGH_LETTERS = 20;
    private static final double MOSTLY_OTHER = 0.5;
    /** So many texts Amazon takes in one question about languages */
    private static final int AT_ONCE = 25;
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?;:()\"\u201c\u201d\u2026\u2013\u2014]+");

    private static final String TYPE = "application/x-amz-json-1.1";
    private static final Pattern ERROR = Pattern.compile("\"__type\"\\s*:\\s*\"(?:[\\w.]*#)?(\\w{1,60})\"");

    /** HTTP/1.1: one request per connection, so one that hangs does not stop the next */
    private static final HttpClient CLIENT = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();

    private final AwsV4HttpSigner signer = AwsV4HttpSigner.create();
    private final AwsBasicCredentials keys;
    private final String region;
    private final URI address;

    /** For each call as a whole */
    Duration limit = Duration.ofSeconds(5);

    AmazonWords (AwsBasicCredentials keys, String region) {
        this(keys, region, URI.create("https://comprehend." + region + ".amazonaws.com/"));
    }

    AmazonWords (AwsBasicCredentials keys, String region, URI address) {
        this.keys = keys;
        this.region = region;
        this.address = address;
    }

    /** The text of the exception never holds what somebody wrote. */
    private static class NoAnswer extends Exception {
        NoAnswer (String why) {
            super(why);
        }
    }

    @Override
    public Answer look (String words) {
        if (!TextCheck.isFine(words)) {
            return Answer.UNSAFE;
        }
        List<String> pieces = pieces(words);
        if (pieces.isEmpty() || pieces.size() > MOST_PIECES) {
            return Answer.UNKNOWN;
        }
        try {
            return !isEnglish(words, pieces) ? Answer.LANGUAGE : isUnsafe(pieces) ? Answer.UNSAFE : Answer.FINE;
        } catch (NoAnswer e) {
            log.error("[CRITICAL] Amazon could not check words: {}", e.getMessage());
            return Answer.UNKNOWN;
        }
    }

    /** Asks for each sentence too, because one in another language hardly counts in a long English text. */
    private boolean isEnglish (String words, List<String> pieces) throws NoAnswer {
        // One sign of another alphabet can be a whole word
        if (words.codePoints().anyMatch(c -> Character.isLetter(c) && Character.UnicodeScript.of(c) != Character.UnicodeScript.LATIN)) {
            return false;
        }
        Stream<String> sentences = SENTENCE_END.splitAsStream(words).map(String::strip).filter(AmazonWords::isLong).flatMap(one -> pieces(one).stream());
        List<String> texts = Stream.concat(pieces.stream(), sentences).distinct().toList();
        for (int from = 0; from < texts.size(); from += AT_ONCE) {
            if (!areEnglish(texts.subList(from, Math.min(from + AT_ONCE, texts.size())))) {
                return false;
            }
        }
        return true;
    }

    private boolean areEnglish (List<String> texts) throws NoAnswer {
        JsonNode results = ask("BatchDetectDominantLanguage", Map.of("TextList", texts)).path("ResultList");
        if (results.size() != texts.size()) {
            throw new NoAnswer("not every language was found");
        }
        boolean all = true;
        // In the order of the texts
        for (int i = 0; i < texts.size(); i++) {
            JsonNode languages = results.get(i).path("Languages");
            if (!languages.isArray()) {
                throw new NoAnswer("no languages");
            }
            double english = 0;
            double other = 0;
            for (JsonNode language : languages) {
                double score = number(language.path("Score"));
                if ("en".equals(language.path("LanguageCode").asText())) {
                    english = score;
                } else {
                    other = Math.max(other, score);
                }
            }
            all &= isLong(texts.get(i)) ? english >= ENGLISH && other < SOME_OTHER : other < MOSTLY_OTHER;
        }
        return all;
    }

    private static boolean isLong (String text) {
        return text.codePoints().filter(Character::isLetter).count() >= ENOUGH_LETTERS;
    }

    private boolean isUnsafe (List<String> pieces) throws NoAnswer {
        JsonNode results = ask("DetectToxicContent", Map.of("LanguageCode", "en",
                "TextSegments", pieces.stream().map(piece -> Map.of("Text", piece)).toList())).path("ResultList");
        if (results.size() != pieces.size()) {
            throw new NoAnswer("not every piece was checked");
        }
        boolean unsafe = false;
        for (JsonNode result : results) {
            if (result.path("Labels").isEmpty()) {
                throw new NoAnswer("a piece without labels");
            }
            for (JsonNode label : result.path("Labels")) {
                Double most = LIMITS.get(label.path("Name").asText());
                unsafe |= most != null && number(label.path("Score")) >= most;
            }
        }
        return unsafe;
    }

    private static double number (JsonNode score) throws NoAnswer {
        if (!score.isNumber()) {
            throw new NoAnswer("no score");
        }
        return score.asDouble();
    }

    private JsonNode ask (String what, Object question) throws NoAnswer {
        // The timeout of HttpRequest ends with the headers, so a slow body could take forever. This one covers all.
        CompletableFuture<HttpResponse<String>> call = CLIENT.sendAsync(signed(what, ContentJson.write(question)),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        try {
            HttpResponse<String> answer = call.get(limit.toMillis(), TimeUnit.MILLISECONDS);
            if (answer.statusCode() != 200) {
                Matcher error = ERROR.matcher(answer.body());
                throw new NoAnswer(what + " " + answer.statusCode() + (error.find() ? " " + error.group(1) : ""));
            }
            return ContentJson.read(answer.body());
        } catch (IllegalStateException e) {
            throw new NoAnswer(what + ", the answer is not JSON");
        } catch (ExecutionException | TimeoutException e) {
            throw new NoAnswer(what + " " + (e instanceof ExecutionException ? e.getCause() : e).getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new NoAnswer(what + " was interrupted");
        } finally {
            call.cancel(true);
        }
    }

    private HttpRequest signed (String what, String body) {
        SdkHttpRequest plain = SdkHttpFullRequest.builder().method(SdkHttpMethod.POST).uri(address)
                .putHeader("Content-Type", TYPE).putHeader("X-Amz-Target", "Comprehend_20171127." + what).build();
        SdkHttpRequest signed = signer.sign(request -> request.identity(keys).request(plain).payload(ContentStreamProvider.fromUtf8String(body))
                .putProperty(AwsV4HttpSigner.SERVICE_SIGNING_NAME, "comprehend").putProperty(AwsV4HttpSigner.REGION_NAME, region)).request();
        HttpRequest.Builder request = HttpRequest.newBuilder(address).POST(HttpRequest.BodyPublishers.ofString(body));
        signed.forEachHeader((name, values) -> {
            // Java writes this one itself, with the same value
            if (!name.equalsIgnoreCase("Host")) {
                values.forEach(value -> request.header(name, value));
            }
        });
        return request.build();
    }

    /** Cut at spaces, and never inside a character. */
    static List<String> pieces (String words) {
        byte[] all = words.getBytes(StandardCharsets.UTF_8);
        List<String> pieces = new ArrayList<>();
        for (int from = 0; from < all.length; ) {
            int to = Math.min(from + PIECE_BYTES, all.length);
            if (to < all.length) {
                int space = to;
                while (space > from && all[space] != ' ') {
                    space--;
                }
                if (space > from) {
                    to = space;
                }
                while ((all[to] & 0xC0) == 0x80) {
                    to--;
                }
            }
            String piece = new String(all, from, to - from, StandardCharsets.UTF_8).strip();
            if (!piece.isEmpty()) {
                pieces.add(piece);
            }
            from = to;
        }
        return pieces;
    }
}
