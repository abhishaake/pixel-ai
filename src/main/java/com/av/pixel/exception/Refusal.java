package com.av.pixel.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

import java.util.LinkedHashMap;
import java.util.Map;

/** A "no" the 8.0 app understands: it reads {@code data.code} and may show the text. */
@Getter
public class Refusal extends RuntimeException {

    private final HttpStatus status;
    private final Map<String, Object> data = new LinkedHashMap<>();

    public Refusal (HttpStatus status, String code, String text) {
        super(text);
        this.status = status;
        data.put("code", code);
    }

    public static Refusal form () {
        return new Refusal(HttpStatus.BAD_REQUEST, "form", "Something in the form is missing. Please check it and try again.");
    }

    public static Refusal missing () {
        return new Refusal(HttpStatus.NOT_FOUND, "missing", "This item is not there any more.");
    }

    public Refusal with (String name, Object value) {
        if (value != null) {
            data.put(name, value);
        }
        return this;
    }
}
