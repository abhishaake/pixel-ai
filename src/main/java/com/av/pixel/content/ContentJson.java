package com.av.pixel.content;

import com.av.pixel.exception.WrongInput;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.stream.Collectors;

/** JSON that is always written in the same way, so the same content always gets the same file name. */
public final class ContentJson {

    /** Refuses unknown fields: a typing mistake must not be ignored silently. */
    private static final ObjectMapper STRICT = JsonMapper.builder()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .serializationInclusion(JsonInclude.Include.NON_NULL)
            .build();

    /** Also sorts maps, for comparing only: the order of effects matters in a published file. */
    private static final ObjectMapper SORTED = STRICT.copy().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    private ContentJson () {
    }

    public static String write (Object value) {
        return write(STRICT, value);
    }

    public static String fingerprint (Object value) {
        return hash(write(SORTED, value).getBytes(StandardCharsets.UTF_8));
    }

    public static JsonNode read (String json) {
        try {
            return STRICT.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    public static <T> T convert (JsonNode node, Class<T> type, String where) {
        try {
            return STRICT.treeToValue(node, type);
        } catch (JsonProcessingException e) {
            throw new WrongInput(where + ": " + problem(e));
        }
    }

    /** Jackson names our classes and repeats what was sent. The owner only needs to know which field it is. */
    private static String problem (JsonProcessingException e) {
        String field = e instanceof JsonMappingException wrong ? wrong.getPath().stream()
                .map(step -> step.getFieldName() != null ? step.getFieldName() : String.valueOf(step.getIndex())).collect(Collectors.joining(".")) : "";
        if (field.isEmpty()) {
            return "it must be a record";
        }
        return e instanceof UnrecognizedPropertyException ? "there is no field " + field : "the field " + field + " has a value of the wrong kind";
    }

    /** The first 16 characters of the SHA-256. The phone can check a downloaded file with it. */
    public static String hash (byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String write (ObjectMapper mapper, Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
