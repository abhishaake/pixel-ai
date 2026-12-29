package com.av.pixel.accounts;

import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.exception.Refusal;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.jobs.Job;
import com.av.pixel.service.UserCreditService;
import com.av.pixel.service.UserTokenService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.Date;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * A guest signs in to an account that is already there. The database can change only one record at a time, so this is a
 * row of steps. Each can be repeated. If the server stops between two of them, a new sign-in or the sweep of
 * {@link Leaving} goes on. Until {@code joinMark} is taken away the join can be called off, afterwards only finished.
 */
@Component
@Slf4j
public class Join {

    public enum Result {
        JOINED,
        /** This guest belongs to another account, or is none any more */
        ELSEWHERE,
        /** The account was deleted just now */
        GONE
    }

    static final Duration STOPPED = Duration.ofMinutes(10);
    private static final int TRIES = 5;

    private final MongoTemplate mongoTemplate;
    private final UserCreditService userCredits;
    private final UserTokenService tokens;
    private final Clock clock;

    @Autowired
    public Join (MongoTemplate mongoTemplate, UserCreditService userCredits, UserTokenService tokens) {
        this(mongoTemplate, userCredits, tokens, Clock.systemUTC());
    }

    Join (MongoTemplate mongoTemplate, UserCreditService userCredits, UserTokenService tokens, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.userCredits = userCredits;
        this.tokens = tokens;
        this.clock = clock;
    }

    /** Throws the refusal {@code running} while something of the guest is being made. */
    public Result join (String guest, String account) {
        if (!close(guest, account)) {
            return Result.ELSEWHERE;
        }
        if (!addTo(account, guest)) {
            change(user(guest).and("joinedTo").is(account), new Update().unset("joinedTo").unset("sweepAt"));
            return Result.GONE;
        }
        User closed = find(guest);
        if (closed.getJoinedAt() != null) {
            return Result.JOINED;
        }
        moveCredits(guest, account);
        moveConsent(closed, account);
        tokens.endAll(guest);
        change(user(guest).and("joinedAt").is(null), new Update().set("joinedAt", Date.from(clock.instant())).unset("sweepAt"));
        return Result.JOINED;
    }

    /** From here on the guest starts nothing new. @return false when it cannot join this account */
    private boolean close (String guest, String account) {
        // Again when another request of the same guest changed something at this very moment
        for (int i = 0; i < TRIES; i++) {
            User now = find(guest);
            boolean isHere = now != null && account.equals(now.getJoinedTo());
            if (isHere && now.getJoinMark() == null) {
                return true;
            }
            boolean isFree = now != null && now.getJoinedTo() == null && Boolean.TRUE.equals(now.getGuest()) && !now.isDeleted();
            if (!isHere && !isFree) {
                return false;
            }
            // Requests that run at the same time share a mark. A new one stands for a new look at the jobs
            String mark = isHere ? now.getJoinMark() : UserTokenHelper.generateToken();
            if (isFree && !change(user(guest).and("guest").is(true).and("deleted").is(false).and("joinedTo").is(null),
                    new Update().set("joinedTo", account).set("joinMark", mark).set("sweepAt", Date.from(clock.instant().plus(STOPPED))))) {
                continue;
            }
            Criteria marked = user(guest).and("joinMark").is(mark);
            if (isBusy(guest)) {
                if (change(marked, new Update().unset("joinedTo").unset("joinMark").unset("sweepAt"))) {
                    throw running();
                }
            } else if (change(marked, new Update().unset("joinMark"))) {
                return true;
            }
        }
        throw SignIn.later();
    }

    /** Asked after the guest was closed. A job that began just before is in the database already. */
    private boolean isBusy (String guest) {
        return mongoTemplate.exists(Query.query(where("userCode").is(guest).and("active").is(true)), Job.class)
                || mongoTemplate.exists(Query.query(where("userCode").is(guest).and("deleted").is(false).and("holds.0").exists(true)), UserCredit.class);
    }

    /** @return false when the account was deleted before the guest was part of it */
    private boolean addTo (String account, String guest) {
        return change(user(account).and("deleted").is(false), new Update().addToSet("joined", guest))
                || mongoTemplate.exists(Query.query(user(account).and("joined").is(guest)), User.class);
    }

    /** How many moved is written together with the empty balance, so a repeat adds the same number. */
    private void moveCredits (String guest, String account) {
        userCredits.createNewUserCredit(guest);
        for (int i = 0; i < TRIES; i++) {
            Criteria balance = where("userCode").is(guest).and("deleted").is(false);
            UserCredit now = mongoTemplate.findOne(Query.query(balance), UserCredit.class);
            if (now.getMovedTo() == null) {
                if (now.getHolds() != null && !now.getHolds().isEmpty()) {
                    log.error("[CRITICAL] {} joined {}, but some of its credits are still set aside. It is tried again", guest, account);
                    throw running();
                }
                int credits = now.getAvailable() == null ? 0 : Math.max(0, now.getAvailable());
                if (mongoTemplate.updateFirst(Query.query(balance.and("available").is(now.getAvailable()).and("movedTo").is(null).and("holds.0").exists(false)),
                        new Update().set("available", 0).set("movedTo", account).set("movedCredits", credits).set("updated", new Date()),
                        UserCredit.class).getMatchedCount() == 0) {
                    // Something was added since we looked
                    continue;
                }
                now.setMovedCredits(credits);
            }
            if (now.getMovedCredits() > 0) {
                userCredits.addCreditsOnce(account, now.getMovedCredits(), "join:" + guest);
            }
            return;
        }
        throw SignIn.later();
    }

    /** What was said last counts, by the guest or by the account. So a repeat never undoes something newer. */
    private void moveConsent (User guest, String account) {
        Criteria open = user(account).and("deleted").is(false);
        if (guest.getConsentStopped() != null) {
            change(open.and("consentAt").not().gte(guest.getConsentStopped()),
                    new Update().max("consentStopped", guest.getConsentStopped()).unset("consentVersion").unset("consentAt"));
        } else if (guest.getConsentVersion() != null) {
            change(open.and("consentVersion").is(null).and("consentStopped").not().gte(guest.getConsentAt()),
                    new Update().set("consentVersion", guest.getConsentVersion()).set("consentAt", guest.getConsentAt()).unset("consentStopped"));
        }
    }

    private User find (String code) {
        return mongoTemplate.findOne(Query.query(user(code)), User.class);
    }

    private boolean change (Criteria which, Update update) {
        return mongoTemplate.updateFirst(Query.query(which), update, User.class).getMatchedCount() == 1;
    }

    private static Criteria user (String code) {
        return where("code").is(code);
    }

    private static Refusal running () {
        return new Refusal(HttpStatus.CONFLICT, "running", "Something is still being made. You can sign in when it's finished.");
    }
}
