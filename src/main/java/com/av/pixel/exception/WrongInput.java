package com.av.pixel.exception;

import org.springframework.http.HttpStatus;

/** Something was written wrongly. The text quotes what was sent, so only the sender may read it, and it never goes to the log. */
public class WrongInput extends Error {

    public WrongInput (String text) {
        super(HttpStatus.BAD_REQUEST, text);
    }
}
