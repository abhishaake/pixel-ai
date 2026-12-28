package com.av.pixel.accounts;

import com.av.pixel.dao.Transactions;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.Job;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import org.bson.types.ObjectId;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** What came in and went out, newest first. Also what this person did as a guest, so a join needs no row of its own. */
@Component
@AllArgsConstructor
public class CreditList {

    static final int PAGE = 30;
    private static final Pattern CURSOR = Pattern.compile("(\\d{1,15}):([0-9a-f]{24})");

    private final MongoTemplate mongoTemplate;
    private final Codes codes;

    /** @param next for the page after this one, or null */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Page (List<Row> rows, String next) {
    }

    /** @param credits below 0 when they were used */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Row (long at, int credits, String what, String title) {
    }

    /** @param before what the page before gave as next, or null */
    public Page page (String userCode, String before) {
        Criteria which = Criteria.where("userCode").in(codes.of(userCode)).and("status").is(OrderStatusEnum.SUCCESS).and("deleted").is(false)
                .and("creditsInvolved").gt(0).and("created").ne(null);
        if (before != null) {
            which = new Criteria().andOperator(which, olderThan(before));
        }
        // One more than needed tells whether there is another page
        List<Transactions> found = mongoTemplate.find(Query.query(which).with(Sort.by(Sort.Direction.DESC, "created", "_id")).limit(PAGE + 1), Transactions.class);
        List<Transactions> rows = found.subList(0, Math.min(PAGE, found.size()));
        Map<String, String> titles = titles(rows);
        return new Page(rows.stream().map(row -> row(row, titles)).toList(), found.size() > PAGE ? cursor(rows.getLast()) : null);
    }

    private static Row row (Transactions row, Map<String, String> titles) {
        String what = switch (row.getOrderType()) {
            case PURCHASE_CREDIT -> "purchase";
            case AD_CREDIT -> "ad";
            case GIFT -> "gift";
            default -> "made";
        };
        int credits = "made".equals(what) ? -row.getCreditsInvolved() : row.getCreditsInvolved();
        return new Row(row.getCreated().getTime(), credits, what, row.getOrderId() == null ? null : titles.get(row.getOrderId()));
    }

    /** Only items that are still there: a deleted one has no title any more. */
    private Map<String, String> titles (List<Transactions> rows) {
        Query query = Query.query(Criteria.where("_id").in(rows.stream().map(Transactions::getOrderId).filter(Objects::nonNull).toList())
                .and("title").ne(null));
        query.fields().include("title");
        return mongoTemplate.find(query, Job.class).stream().collect(Collectors.toMap(Job::getId, Job::getTitle));
    }

    private static String cursor (Transactions last) {
        String text = last.getCreated().getTime() + ":" + last.getId().toHexString();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    /** It can be changed by anybody, but the question always asks only for rows of this user. */
    private static Criteria olderThan (String cursor) {
        try {
            Matcher parts = CURSOR.matcher(new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8));
            if (parts.matches()) {
                Date created = new Date(Long.parseLong(parts.group(1)));
                return new Criteria().orOperator(Criteria.where("created").lt(created),
                        Criteria.where("created").is(created).and("_id").lt(new ObjectId(parts.group(2))));
            }
        } catch (IllegalArgumentException e) {
            // Not written by us
        }
        throw new Refusal(HttpStatus.BAD_REQUEST, "form", "Please open this list again.");
    }
}
