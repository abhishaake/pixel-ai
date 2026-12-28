package com.av.pixel.notices;

import com.av.pixel.content.AdminLog;
import com.av.pixel.notices.Edits.Problem;
import com.av.pixel.notices.Features.Switches;
import com.av.pixel.notices.Messages.Alert;
import com.av.pixel.notices.Messages.Saved;
import com.av.pixel.request.v2.FeaturesRequest;
import com.av.pixel.request.v2.MessagesRequest;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** The switches and the texts of messages, for the admin page. */
@Component
public class NoticeDesk {

    public static final String WEEKLY = "weekly";
    public static final String FRIEND = "friend";
    static final int LONGEST_TITLE = 60;
    static final int LONGEST_BODY = 120;
    private static final Pattern PLACES = Pattern.compile(Pattern.quote(Messages.EFFECT) + "|" + Pattern.quote(Messages.CREDITS));

    private final MongoTemplate mongoTemplate;
    private final Features features;
    private final Messages messages;
    private final Outbox outbox;
    private final ApplePush apple;
    private final AdminLog adminLog;
    private final Clock clock;

    @Autowired
    public NoticeDesk (MongoTemplate mongoTemplate, Features features, Messages messages, Outbox outbox, ApplePush apple, AdminLog adminLog) {
        this(mongoTemplate, features, messages, outbox, apple, adminLog, Clock.systemUTC());
    }

    NoticeDesk (MongoTemplate mongoTemplate, Features features, Messages messages, Outbox outbox, ApplePush apple, AdminLog adminLog, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.features = features;
        this.messages = messages;
        this.outbox = outbox;
        this.apple = apple;
        this.adminLog = adminLog;
        this.clock = clock;
    }

    /** @param lastProblem Apple's word, or null. Only what this server heard since it was started */
    public record Push (boolean on, long sentToday, long givenUpToday, long waiting, String lastProblem) {
    }

    public record Shown (Long updated, boolean ready, boolean ideas, boolean weekly, boolean friend, Push push) {
    }

    public record Texts (Long updated, Map<String, String> texts, Alert example) {
    }

    public Shown features () {
        Switches now = features.now();
        Date midnight = Date.from(clock.instant().truncatedTo(ChronoUnit.DAYS));
        return new Shown(Edits.millis(now.getUpdated()), now.isReady(), now.isIdeas(), now.isWeekly(), now.isFriend(),
                new Push(apple.isOn(), outbox.sentSince(midnight), outbox.givenUpSince(midnight), outbox.waiting(), apple.lastProblem()));
    }

    /** A switch that is not named stays as it is. */
    public Shown save (FeaturesRequest request) {
        Switches before = features.now();
        Edits.check(request.getUpdated(), before.getUpdated());
        Switches after = new Switches().setReady(or(request.getReady(), before.isReady())).setIdeas(or(request.getIdeas(), before.isIdeas()))
                .setWeekly(or(request.getWeekly(), before.isWeekly())).setFriend(or(request.getFriend(), before.isFriend()))
                .setUpdated(Edits.next(now(), before.getUpdated()));
        Edits.replace(mongoTemplate, Features.ID, after, before.getUpdated());
        adminLog.write("switch features", "ready " + after.isReady() + ", ideas " + after.isIdeas() + ", weekly " + after.isWeekly() + ", friend " + after.isFriend());
        return features();
    }

    /** One of them alone, from the page about how the server is doing. */
    public Shown turn (String id, boolean on) {
        FeaturesRequest request = new FeaturesRequest().setUpdated(Edits.millis(features.now().getUpdated()));
        return save(WEEKLY.equals(id) ? request.setWeekly(on) : request.setFriend(on));
    }

    public Texts messages () {
        return new Texts(Edits.millis(messages.updated()), messages.texts(), messages.example());
    }

    /** A text that is not named goes back to the usual one. */
    public Texts save (MessagesRequest request) {
        Date before = messages.updated();
        Edits.check(request.getUpdated(), before);
        Map<String, String> texts = new LinkedHashMap<>();
        if (request.getTexts() != null) {
            request.getTexts().forEach((name, text) -> texts.put(name, StringUtils.strip(text)));
        }
        Edits.check(problems(texts));
        Edits.replace(mongoTemplate, Messages.ID, new Saved().setTexts(texts).setUpdated(Edits.next(now(), before)), before);
        adminLog.write("change messages", String.join(", ", texts.keySet()));
        return messages();
    }

    private static List<Problem> problems (Map<String, String> texts) {
        List<Problem> problems = new ArrayList<>();
        texts.forEach((name, text) -> {
            if (!Messages.TEXTS.containsKey(name)) {
                problems.add(new Problem(name, "There is no text with this name"));
                return;
            }
            int longest = name.endsWith("Title") ? LONGEST_TITLE : LONGEST_BODY;
            if (StringUtils.isBlank(text) || text.codePointCount(0, text.length()) > longest) {
                problems.add(new Problem(name, "It must have 1 to " + longest + " letters"));
            } else if (StringUtils.containsAny(PLACES.matcher(text).replaceAll(""), '{', '}')) {
                problems.add(new Problem(name, "Only {effect} and {credits} are filled in"));
            }
        });
        return problems;
    }

    private static boolean or (Boolean wanted, boolean before) {
        return wanted == null ? before : wanted;
    }

    private Date now () {
        return Date.from(clock.instant());
    }
}
