package com.av.pixel.notices;

import com.av.pixel.accounts.Codes;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.jobs.Job;
import com.av.pixel.jobs.Job.Outcome;
import com.av.pixel.jobs.JobStore;
import com.av.pixel.notices.ApplePush.Answer;
import com.av.pixel.notices.ApplePush.Letter;
import com.av.pixel.notices.Messages.Alert;
import com.av.pixel.offers.OfferPerson.Given;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * One thread of our own that tells people that their item is ready. It works from what is in the database, so a server
 * can stop at any line and another one goes on. A phone may then get the same message twice, but it shows it once.
 */
@Component
@Slf4j
public class NoticeWorker {

    /** So long an app that is open has time to say that somebody saw the item. */
    static final Duration FIRST_PAUSE = Duration.ofSeconds(3);
    /** Later than that nobody wants to hear it any more. */
    static final Duration GIVE_UP = Duration.ofHours(1);
    /** Apple keeps it for a phone that is off. */
    static final Duration LASTS = Duration.ofHours(24);
    private static final Duration PAUSE = Duration.ofSeconds(1);
    private static final Duration LOOK_AT_PROGRESS = Duration.ofSeconds(2);
    private static final Duration LOOK_FOR_IDEAS = Duration.ofMinutes(1);
    private static final Duration FINISH = Duration.ofSeconds(30);
    private static final int BATCH = 100;

    private final Notices notices;
    private final Features features;
    private final Outbox outbox;
    private final Devices devices;
    private final Activities activities;
    private final Ideas ideas;
    private final OfferNotices offerNotices;
    private final Messages messages;
    private final ApplePush apple;
    private final JobStore jobs;
    private final Codes codes;
    private final Clock clock;
    private Instant nextProgress = Instant.MIN;
    private Instant nextIdeas = Instant.MIN;
    /** The ideas of this minute have not begun yet */
    private boolean isIdeasNext;
    private volatile boolean isStopping;
    private Thread thread;

    @Autowired
    public NoticeWorker (Notices notices, Features features, Outbox outbox, Devices devices, Activities activities, Ideas ideas, OfferNotices offerNotices, Messages messages,
                         ApplePush apple, JobStore jobs, Codes codes) {
        this(notices, features, outbox, devices, activities, ideas, offerNotices, messages, apple, jobs, codes, Clock.systemUTC());
    }

    NoticeWorker (Notices notices, Features features, Outbox outbox, Devices devices, Activities activities, Ideas ideas, OfferNotices offerNotices, Messages messages,
                  ApplePush apple, JobStore jobs, Codes codes, Clock clock) {
        this.notices = notices;
        this.features = features;
        this.outbox = outbox;
        this.devices = devices;
        this.activities = activities;
        this.ideas = ideas;
        this.offerNotices = offerNotices;
        this.messages = messages;
        this.apple = apple;
        this.jobs = jobs;
        this.codes = codes;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start () {
        if (isStopping || thread != null || !notices.isOn()) {
            return;
        }
        thread = Thread.ofPlatform().name("notice-worker").daemon().start(this::run);
        log.info("Messages to phones are on");
    }

    /** What it does not finish is repeated by another server. */
    @PreDestroy
    public void stop () throws InterruptedException {
        Thread running;
        synchronized (this) {
            isStopping = true;
            running = thread;
        }
        notices.wake();
        if (running != null) {
            running.join(FINISH.toMillis());
        }
    }

    private void run () {
        while (!isStopping) {
            boolean worked = false;
            try {
                worked = turn();
            } catch (Throwable e) {
                // The database is away, or we ran out of memory. This thread must go on in any case
                log.error("The messages could not be sent: {}", e.getClass().getSimpleName());
            }
            try {
                if (!worked) {
                    notices.await(PAUSE);
                }
            } catch (InterruptedException e) {
                // Nobody stops us in this way
            }
        }
    }

    /** @return false when no item, no message and nobody who may get an idea was waiting */
    boolean turn () {
        boolean worked = writeDown();
        OutboxRow row = outbox.claim();
        if (row != null) {
            deliver(row);
            worked = true;
        }
        if (!clock.instant().isBefore(nextProgress)) {
            nextProgress = clock.instant().plus(LOOK_AT_PROGRESS);
            try {
                activities.look();
            } catch (RuntimeException e) {
                log.error("The progress on lock screens could not be sent: {}", e.getClass().getSimpleName());
            }
        }
        // Others may be waiting for a message about an item
        if (row == null || row.hasTime()) {
            boolean isMinute = !clock.instant().isBefore(nextIdeas);
            if (isMinute) {
                nextIdeas = clock.instant().plus(LOOK_FOR_IDEAS);
                isIdeasNext = true;
            }
            // An offer ends soon and an idea can wait, and nobody gets both in one week
            boolean isMore = choose("offer", isMinute ? offerNotices::begin : null, offerNotices::goOn);
            if (!isMore) {
                isMore = choose("idea", isIdeasNext ? ideas::begin : null, ideas::goOn);
                isIdeasNext = false;
            }
            worked |= isMore;
        }
        return worked;
    }

    /** One that fails does not stop the other. @param begin null when it began before @return whether there is more to do in this minute */
    private static boolean choose (String what, Runnable begin, BooleanSupplier goOn) {
        try {
            if (begin != null) {
                begin.run();
            }
            return goOn.getAsBoolean();
        } catch (RuntimeException e) {
            log.error("Nobody could be chosen for an {}: {}", what, e.getClass().getSimpleName());
            return false;
        }
    }

    /** First the message is written and then the mark is taken away, so a stop in between only repeats it. */
    private boolean writeDown () {
        List<Job> ended = jobs.toTell(BATCH);
        for (Job job : ended) {
            outbox.add(new OutboxRow().setId(OutboxRow.ready(job.getId())).setUserCode(job.getUserCode()).setJob(job.getId())
                    .setKind(job.getOutcome() == Outcome.DONE ? OutboxRow.READY : OutboxRow.FAILED_ITEM)
                    .setCreated(job.getEnded()).setDue(Date.from(job.getEnded().toInstant().plus(FIRST_PAUSE))));
            jobs.told(job.getId());
        }
        return !ended.isEmpty();
    }

    private void deliver (OutboxRow row) {
        try {
            send(row);
        } catch (RuntimeException e) {
            // Only the kind of error: its text can repeat the address of a phone
            log.error("Message {} stopped, try {}: {}", row.getId(), row.getTries(), e.getClass().getSimpleName());
            outbox.later(row);
        }
    }

    private void send (OutboxRow row) {
        // Everything is read again, because it may have been waiting for a while
        List<String> family = codes.of(row.getUserCode());
        if (OutboxRow.IDEA.equals(row.getKind())) {
            sendIdea(row, family);
            return;
        }
        if (OutboxRow.OFFER.equals(row.getKind())) {
            sendOffer(row, family);
            return;
        }
        Job job = jobs.find(row.getJob());
        if (job == null || job.getDeleted() != null || job.getSeen() != null || !features.now().isReady() || !codes.isOpen(family.getFirst())) {
            outbox.end(row, OutboxRow.NOT_NEEDED);
            return;
        }
        if (isTooLate(row)) {
            giveUp(row);
            return;
        }
        send(row, letter(row, job), devices.forWork(family));
    }

    private void sendIdea (OutboxRow row, List<String> family) {
        Suggestion idea = ideas.running(row.getIdea());
        if (idea == null || !codes.isOpen(family.getFirst())) {
            outbox.end(row, OutboxRow.NOT_NEEDED);
            return;
        }
        Device phone = ideas.phone(family);
        sendWithTime(row, family, phone, phone != null && ideas.isDaytime(phone), () -> Ideas.letter(row.getId(), idea, idea.getTitle(), ideas.untilEvening(phone)));
    }

    private void sendOffer (OutboxRow row, List<String> family) {
        if (row.isByHand()) {
            sendByHand(row, family);
            return;
        }
        Given offer = offerNotices.offer(family, row.getIdea());
        if (offer == null) {
            outbox.end(row, OutboxRow.NOT_NEEDED);
            return;
        }
        Device phone = offerNotices.phone(family);
        sendWithTime(row, family, phone, phone != null && offerNotices.isNextDay(phone, offer), () -> offerNotices.letter(row, offer, phone));
    }

    /** Somebody wanted this one to go out, so at night it waits, and for a while also when it is our own fault. */
    private void sendByHand (OutboxRow row, List<String> family) {
        Device phone = offerNotices.phone(family);
        if (phone == null || !row.getDone().isEmpty()) {
            send(row, null, List.of());
            return;
        }
        if (isTooLate(row) || phone.getZone() == null) {
            giveUp(row);
            return;
        }
        if (offerNotices.isPaused()) {
            outbox.later(row);
            return;
        }
        String what = OutboxRow.OFFER + ":" + row.getIdea();
        if (!ideas.isDaytime(phone)) {
            Instant morning = ideas.nextDaytime(phone);
            ideas.moveWeek(family, what, morning);
            outbox.postpone(row, Date.from(morning));
            return;
        }
        Given offer = ideas.isWeekTaken(family, what) ? null : offerNotices.byHand(family, row.getIdea());
        if (offer == null) {
            outbox.end(row, OutboxRow.NOT_NEEDED);
            return;
        }
        send(row, offerNotices.letter(row, offer, phone), List.of(phone));
    }

    /** @param isTime whether this phone may get it at this hour */
    private void sendWithTime (OutboxRow row, List<String> family, Device phone, boolean isTime, Supplier<Letter> letter) {
        if (isTooLate(row) || phone != null && !isTime) {
            // Better none than one at night
            giveUp(row);
            return;
        }
        if (phone == null || !row.getDone().isEmpty()) {
            // One phone only. If a server stopped right after Apple took it, no other phone gets it
            send(row, null, List.of());
            return;
        }
        if (ideas.wasHereToday(family, phone)) {
            // Somebody opened the app since this person was chosen
            outbox.end(row, OutboxRow.NOT_NEEDED);
            return;
        }
        send(row, letter.get(), List.of(phone));
    }

    private boolean isTooLate (OutboxRow row) {
        return row.getCreated().toInstant().plus(GIVE_UP).isBefore(clock.instant());
    }

    private void giveUp (OutboxRow row) {
        log.warn("Message {} was given up after {} tries", row.getId(), row.getTries());
        outbox.end(row, OutboxRow.GIVEN_UP);
    }

    /** To each phone that does not have it yet. */
    private void send (OutboxRow row, Letter letter, List<Device> phones) {
        boolean isLater = false;
        boolean isRefused = false;
        for (Device phone : phones) {
            String print = UserTokenHelper.hash(phone.getId());
            if (row.getDone().contains(print)) {
                continue;
            }
            if (!outbox.renew(row)) {
                return;
            }
            Answer answer = apple.send(phone.getId(), phone.isSandbox(), letter, id(row.getId(), phone));
            switch (answer.verdict()) {
                case TAKEN -> {
                    if (!outbox.taken(row, print)) {
                        return;
                    }
                }
                case GONE -> isLater |= !devices.gone(phone, answer.since());
                case LATER -> isLater = true;
                case REFUSED -> isRefused = true;
                case NO_ANSWER, OUR_KEY -> {
                    // The other phones would get the same answer
                    outbox.later(row);
                    return;
                }
            }
        }
        if (isLater) {
            outbox.later(row);
        } else if (!row.getDone().isEmpty()) {
            if (outbox.end(row, OutboxRow.SENT) && row.hasTime()) {
                ideas.sent(row);
            }
        } else if (isRefused) {
            outbox.end(row, OutboxRow.FAILED);
        } else {
            outbox.nobody(row);
        }
    }

    /** Holds nothing that somebody wrote or sent us, and not the code of the user. */
    private Letter letter (OutboxRow row, Job job) {
        Alert alert = messages.about(job);
        Map<String, Object> texts = new LinkedHashMap<>();
        texts.put("title", alert.title());
        texts.put("body", alert.body());
        Map<String, Object> aps = new LinkedHashMap<>();
        aps.put("alert", texts);
        aps.put("sound", "default");
        aps.put("badge", 1);
        aps.put("thread-id", "items");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("aps", aps);
        body.put("kind", row.getKind());
        body.put("job", job.getPhoneId());
        // Apple allows 64 bytes. A fingerprint, because the id of an item begins with the code of the user
        return new Letter(ApplePush.ALERT, 10, LASTS, UserTokenHelper.hash(job.getId()).substring(0, 32), body);
    }

    /** The same each time, so that Apple and the phone know a repeated one. */
    static String id (String row, Device phone) {
        return UUID.nameUUIDFromBytes((row + ":" + phone.getId()).getBytes(StandardCharsets.UTF_8)).toString();
    }
}
