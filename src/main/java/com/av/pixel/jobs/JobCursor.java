package com.av.pixel.jobs;

import com.av.pixel.exception.Refusal;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Date;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The last item of a page. It needs no signature: whoever changes it still sees only their own items. */
record JobCursor (Date created, String id) {

    private static final Pattern TEXT = Pattern.compile("(\\d{1,15}) ([\\w-]{1,80}:[0-9a-f-]{36})");

    static JobCursor of (Job last) {
        return new JobCursor(last.getCreated(), last.getId());
    }

    String text () {
        return Base64.getUrlEncoder().withoutPadding().encodeToString((created.getTime() + " " + id).getBytes(StandardCharsets.UTF_8));
    }

    /** @return null when there is none */
    static JobCursor read (String text) {
        if (text == null) {
            return null;
        }
        try {
            Matcher parts = TEXT.matcher(new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8));
            if (parts.matches()) {
                return new JobCursor(new Date(Long.parseLong(parts.group(1))), parts.group(2));
            }
        } catch (IllegalArgumentException e) {
            // Not from us
        }
        throw Refusal.form();
    }
}
