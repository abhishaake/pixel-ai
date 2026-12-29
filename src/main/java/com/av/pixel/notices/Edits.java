package com.av.pixel.notices;

import com.av.pixel.exception.Refusal;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndReplaceOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;

import java.util.Date;
import java.util.List;
import java.util.Objects;

/** Changes from the admin page. Nobody writes over what somebody else has changed in the meantime. */
public final class Edits {

    private Edits () {
    }

    /** What is wrong, and in which field. */
    public record Problem (String field, String text) {
    }

    /** @param seen when the record was changed last, as the page knows it. Null when there was none */
    public static void check (Long seen, Date updated) {
        if (!Objects.equals(seen, millis(updated))) {
            throw changed();
        }
    }

    public static void check (List<Problem> problems) {
        if (!problems.isEmpty()) {
            throw new Refusal(HttpStatus.BAD_REQUEST, "problems", "Please correct this first.").with("problems", problems);
        }
    }

    /** Always later than the one before, also within one millisecond. */
    public static Date next (Date now, Date before) {
        return before == null || now.after(before) ? now : new Date(before.getTime() + 1);
    }

    /** One step, for a table with one record. */
    public static <T> void replace (MongoTemplate mongoTemplate, String id, T row, Date before) {
        try {
            mongoTemplate.findAndReplace(Query.query(Criteria.where("_id").is(id).and("updated").is(before)), row, FindAndReplaceOptions.options().upsert());
        } catch (DuplicateKeyException e) {
            throw changed();
        }
    }

    static Refusal changed () {
        return new Refusal(HttpStatus.CONFLICT, "changed", "Somebody else changed this just now. Look again and repeat.");
    }

    public static Long millis (Date date) {
        return date == null ? null : date.getTime();
    }
}
