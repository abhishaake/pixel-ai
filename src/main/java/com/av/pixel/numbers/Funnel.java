package com.av.pixel.numbers;

import com.av.pixel.content.ContentPublisher;
import com.av.pixel.exception.Refusal;
import com.av.pixel.offers.OfferSettings;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/** Where phones are lost on the way to the first result and to the first payment, and what got in the way. See {@link Steps}. */
@Component
public class Funnel {

    private final MongoTemplate mongoTemplate;
    private final ContentPublisher content;
    private final Clock clock;

    @Autowired
    public Funnel (MongoTemplate mongoTemplate, ContentPublisher content) {
        this(mongoTemplate, content, Clock.systemUTC());
    }

    Funnel (MongoTemplate mongoTemplate, ContentPublisher content, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.content = content;
        this.clock = clock;
    }

    /** @param phones that were here first in these days, and ever reached it */
    public record Step (String name, long phones) {
    }

    /** @param times once for each phone and day */
    public record Blocker (String name, long times) {
    }

    /** Each special offer counts once, on the day it happened. @param normal the normal pack was bought while the offer was there */
    public record Offers (boolean on, long given, long seen, long bought, long normal) {
    }

    /**
     * @param okIsOff  the sheet that asks for permission is switched off now
     * @param blockers only those that happened, the most frequent first
     */
    public record Report (String from, String to, boolean okIsOff, List<Step> result, List<Step> pay, List<Blocker> blockers,
                          Offers offer) {
    }

    /** @param days 7, 30 or 90, and today is one of them */
    public Report of (int days) {
        if (!Numbers.PERIODS.contains(days)) {
            throw Refusal.form();
        }
        LocalDate today = LocalDate.now(clock), from = today.minusDays(days - 1);
        Map<String, Long> first = sums(Steps.FIRST, from, today), daily = sums(Steps.DAY, from, today);
        List<Blocker> blockers = Steps.BLOCKERS.stream().filter(daily::containsKey).map(name -> new Blocker(name, daily.get(name)))
                .sorted(Comparator.comparingLong(Blocker::times).reversed()).toList();
        return new Report(from.toString(), today.toString(), content.state().isOffConsent(), steps(Steps.RESULT, first), steps(Steps.PAY, first), blockers,
                offers(daily));
    }

    private Offers offers (Map<String, Long> daily) {
        return new Offers(OfferSettings.now(mongoTemplate).isOn(), daily.getOrDefault(Steps.OFFER_GIVEN, 0L), daily.getOrDefault(Steps.OFFER_SEEN, 0L),
                daily.getOrDefault(Steps.OFFER_BOUGHT, 0L), daily.getOrDefault(Steps.OFFER_NORMAL, 0L));
    }

    private static List<Step> steps (List<String> names, Map<String, Long> sums) {
        return names.stream().map(name -> new Step(name, sums.getOrDefault(name, 0L))).toList();
    }

    /** The id begins with the kind and the day, so this needs no index of its own. */
    private Map<String, Long> sums (String kind, LocalDate from, LocalDate to) {
        Query query = Query.query(where("_id").gte(kind + ":" + from).lt(kind + ":" + to.plusDays(1)));
        return mongoTemplate.find(query, StepSum.class).stream().collect(Collectors.groupingBy(StepSum::getName, Collectors.summingLong(StepSum::getCount)));
    }
}
