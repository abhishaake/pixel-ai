package com.av.pixel.content;

import com.av.pixel.content.draft.Effect;
import com.av.pixel.exception.WrongInput;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ContentJsonTest {

    /** The owner reads this, so it names the field and never a class of the server. */
    @Test
    void aWrongRecordSaysWhichField () {
        assertEquals("Effect hug: there is no field form.0.colour", wrong("{\"form\":[{\"colour\":\"red\"}]}"));
        assertEquals("Effect hug: the field credits has a value of the wrong kind", wrong("{\"credits\":\"my words\"}"));
        assertEquals("Effect hug: the field form has a value of the wrong kind", wrong("{\"form\":{\"a\":1}}"));
        assertEquals("Effect hug: it must be a record", wrong("[1]"));
    }

    private static String wrong (String json) {
        return assertThrows(WrongInput.class, () -> ContentJson.convert(ContentJson.read(json), Effect.class, "Effect hug")).getMessage();
    }
}
