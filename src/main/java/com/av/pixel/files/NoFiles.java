package com.av.pixel.files;

import com.av.pixel.exception.Refusal;
import org.springframework.http.HttpStatus;

import java.time.Duration;

/** While nobody has chosen where files go. */
class NoFiles implements PrivateFiles {

    @Override
    public void put (String key, byte[] body, String type) {
        throw off();
    }

    @Override
    public byte[] get (String key) {
        throw off();
    }

    @Override
    public void delete (String key) {
        throw off();
    }

    @Override
    public String link (String key, Duration lasts) {
        throw off();
    }

    @Override
    public String forEngine (String key, String type, Duration lasts) {
        throw off();
    }

    @Override
    public Upload upload (String key, String type, int bytes, Duration lasts) {
        throw off();
    }

    private static Refusal off () {
        return new Refusal(HttpStatus.SERVICE_UNAVAILABLE, "later", "This is not available right now. Please try again later.");
    }
}
