package com.av.pixel.accounts;

import com.av.pixel.apple.AppleSignIn;
import com.av.pixel.dao.Generations;
import com.av.pixel.dao.ImageFlag;
import com.av.pixel.dao.LikeGenerationMap;
import com.av.pixel.dao.NotificationHistory;
import com.av.pixel.dao.User;
import com.av.pixel.exception.AuthenticationException;
import com.av.pixel.exception.Refusal;
import com.av.pixel.jobs.UserFiles;
import com.av.pixel.library.OldItems;
import com.av.pixel.service.UserTokenService;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * Deletes an account. The first step closes it for good and frees the identity, everything else follows in a sweep that
 * can stop anywhere and be repeated. The sweep also finishes joins that stopped half way.
 */
@Component
@Slf4j
public class Leaving {

    /** @param field where the user code is */
    record Table (String name, String field) {
    }

    public static final String FRIEND_CODES = "friend_codes";

    static final List<Table> DELETED = List.of(
            new Table("user_token", "userCode"),
            new Table("user_login_code", "userCode"),
            new Table("notification_history", "userCode"),
            new Table("generation_history", "userCode"),
            new Table("image_flags", "userCode"),
            new Table("upload_moderation_logs", "userCode"),
            new Table("email_tracking_events", "userId"),
            new Table("help_requests", "userCode"),
            new Table("user_block_mapping", "userCode"),
            // The rows of others hold the name of this user
            new Table("user_block_mapping", "blockedUserCode"),
            new Table("devices", "userCode"),
            new Table("outbox", "userCode"),
            new Table("activities", "userCode"),
            new Table("idea_people", "userCode"),
            new Table("offer_people", "userCode"),
            new Table("events", "userCode"),
            new Table("visits", "userCode"),
            new Table(FRIEND_CODES, "userCode"),
            new Table("friends", "userCode"));
    /** Not simply by their code. These parts know the files, and what others see. */
    static final Set<String> DELETED_BY_PARTS = Set.of("like_generation_map", "generations", "video_effect_jobs", "photos", "gen_jobs");
    /** Without personal data: for accounting, and so that nothing is paid out twice and nobody gets free of a stop */
    static final Set<String> KEPT = Set.of("user_credit", "transactions", "credit_claims", "user_tries", "ai_spend", "admin_log", "stopped_users");

    static final Duration PAUSE = Duration.ofMinutes(5);
    static final Duration OFTEN = Duration.ofHours(1);
    static final Duration LATE = Duration.ofHours(24);
    /** The old video company can finish something a day later. */
    static final Duration LAST = Duration.ofHours(25);

    private final MongoTemplate mongoTemplate;
    private final Codes codes;
    private final Identities identities;
    private final Join join;
    private final UserTokenService tokens;
    private final UserFiles userFiles;
    private final OldItems oldItems;
    private final AppleSignIn appleSignIn;
    private final Clock clock;

    @Autowired
    public Leaving (MongoTemplate mongoTemplate, Codes codes, Identities identities, Join join, UserTokenService tokens, UserFiles userFiles,
                    OldItems oldItems, AppleSignIn appleSignIn) {
        this(mongoTemplate, codes, identities, join, tokens, userFiles, oldItems, appleSignIn, Clock.systemUTC());
    }

    Leaving (MongoTemplate mongoTemplate, Codes codes, Identities identities, Join join, UserTokenService tokens, UserFiles userFiles,
             OldItems oldItems, AppleSignIn appleSignIn, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.codes = codes;
        this.identities = identities;
        this.join = join;
        this.tokens = tokens;
        this.userFiles = userFiles;
        this.oldItems = oldItems;
        this.appleSignIn = appleSignIn;
        this.clock = clock;
    }

    /** @param appleCode for Sign in with Apple, or null */
    public void start (String userCode, String appleCode) {
        User user = mongoTemplate.findOne(Query.query(user(userCode)), User.class);
        if (user == null || user.getJoinedTo() != null) {
            throw new AuthenticationException();
        }
        if (user.getLeaving() == null) {
            StoppedUser stopped = StoppedUsers.find(mongoTemplate, codes.of(userCode));
            identities.rememberLeft(user, now(), stopped == null ? null : stopped.getReason());
            Update closed = new Update().set("leaving", now()).set("deleted", true).set("sweepAt", now())
                    .unset("appleSubject").unset("googleSubject").unset("provider").unset("email").unset("phone").unset("password")
                    .unset("imageUrl").unset("consentVersion").unset("consentAt").unset("consentStopped");
            Criteria open = user(userCode).and("deleted").is(false).and("joinedTo").is(null);
            if (mongoTemplate.updateFirst(Query.query(open), closed, User.class).getMatchedCount() == 0) {
                throw new AuthenticationException();
            }
        }
        // It is decided now. What does not work here is done by the sweep.
        List<String> family = codes.of(userCode);
        family.forEach(this::close);
        if (StringUtils.isNotBlank(appleCode)) {
            attempt("Sign in with Apple", () -> tellApple(userCode, appleCode));
        }
    }

    private void close (String code) {
        attempt("sessions", () -> {
            tokens.endAll(code);
            // Also the guests that joined: nothing asks for them any more
            mongoTemplate.updateFirst(Query.query(user(code)), Update.update("deleted", true), User.class);
            return true;
        });
        attempt("public posts", () -> {
            oldItems.hideAll(code);
            return true;
        });
    }

    private boolean tellApple (String userCode, String appleCode) {
        String token = appleSignIn.exchange(appleCode);
        if (token == null) {
            return false;
        }
        mongoTemplate.updateFirst(Query.query(user(userCode)), Update.update("appleRefresh", token), User.class);
        return revoke(userCode, token);
    }

    private boolean revoke (String userCode, String token) {
        if (!appleSignIn.revoke(token)) {
            return false;
        }
        mongoTemplate.updateFirst(Query.query(user(userCode)), new Update().unset("appleRefresh"), User.class);
        return true;
    }

    // fixedRate, because all fixedDelay jobs share one thread here and one that hangs would stop this one too
    @Scheduled(fixedRate = 300_000, initialDelay = 60_000)
    public void sweep () {
        for (User user = claim(); user != null; user = claim()) {
            try {
                if (user.getLeaving() != null) {
                    clean(user);
                } else {
                    join.join(user.getCode(), user.getJoinedTo());
                }
            } catch (Refusal e) {
                log.warn("{} could not join {} yet: {}", user.getCode(), user.getJoinedTo(), e.getData().get("code"));
            } catch (RuntimeException e) {
                log.error("[CRITICAL] The sweep stopped at {}: {}", user.getCode(), e.getClass().getSimpleName());
            }
        }
    }

    /** One step, so two servers never work on the same user. */
    private User claim () {
        return mongoTemplate.findAndModify(Query.query(where("sweepAt").lte(now())).with(Sort.by("sweepAt")),
                Update.update("sweepAt", in(clock.instant().toEpochMilli(), PAUSE)), FindAndModifyOptions.options().returnNew(true), User.class);
    }

    private void clean (User user) {
        long since = user.getLeaving().getTime();
        boolean isLast = !now().before(in(since, LAST));
        List<String> family = codes.of(user.getCode());
        boolean isClean = true;
        for (String code : family) {
            close(code);
            isClean &= deleteAll(code, user.getFirstName());
        }
        boolean isRevoked = user.getAppleRefresh() == null || attempt("Sign in with Apple", () -> revoke(user.getCode(), user.getAppleRefresh()));

        if (!isClean) {
            if (!now().before(in(since, LATE))) {
                log.error("[CRITICAL] {} deleted the account more than a day ago, and something is still here", user.getCode());
            }
        } else if (isLast) {
            mongoTemplate.updateMulti(Query.query(where("code").in(family)), new Update().unset("firstName").unset("lastName")
                    .unset("appleRefresh").unset("sweepAt").set("left", now()), User.class);
        } else if (isRevoked && !now().before(in(since, OFTEN))) {
            mongoTemplate.updateFirst(Query.query(user(user.getCode())), Update.update("sweepAt", in(since, LAST)), User.class);
        }
    }

    /** @return false when something is left */
    private boolean deleteAll (String code, String name) {
        boolean all = attempt("jobs and photos", () -> userFiles.deleteAll(code));
        all &= attempt("likes", () -> {
            // First, because only the likes tell where the name was written
            deleteNameAtOthers(code, name);
            mongoTemplate.remove(Query.query(where("userCode").is(code)), LikeGenerationMap.class);
            return true;
        });
        all &= attempt("old items", () -> {
            Query mine = Query.query(where("userCode").is(code));
            List<String> pictures = mongoTemplate.findDistinct(mine, "_id", Generations.class, ObjectId.class).stream().map(ObjectId::toHexString).toList();
            mongoTemplate.remove(Query.query(where("genId").in(pictures)), ImageFlag.class);
            mongoTemplate.remove(Query.query(where("generationId").in(pictures)), LikeGenerationMap.class);
            return oldItems.deleteAll(code);
        });
        all &= attempt("friends", () -> {
            // The row is about the friend, who still gets what we promised
            mongoTemplate.updateMulti(Query.query(where("inviter").is(code)), new Update().unset("inviter"), "friends");
            return true;
        });
        for (Table table : DELETED) {
            all &= attempt(table.name(), () -> {
                mongoTemplate.remove(Query.query(where(table.field()).is(code)), table.name());
                return true;
            });
        }
        return all;
    }

    /** "Anna liked your picture", with the address of the picture, is in the notifications of its owner. */
    private void deleteNameAtOthers (String code, String name) {
        if (StringUtils.isBlank(name) || Set.of(Guests.NAME, SignIn.NO_NAME).contains(name)) {
            return;
        }
        for (LikeGenerationMap like : mongoTemplate.find(Query.query(where("userCode").is(code)), LikeGenerationMap.class)) {
            Generations picture = mongoTemplate.findById(like.getGenerationId(), Generations.class);
            String address = picture == null || picture.getImages() == null || picture.getImages().isEmpty() ? null : picture.getImages().getFirst().getThumbnail();
            if (address != null) {
                Criteria both = new Criteria().andOperator(where("content").regex(Pattern.quote(name)), where("content").regex(Pattern.quote(address)));
                mongoTemplate.updateMulti(Query.query(where("userCode").is(picture.getUserCode())),
                        new Update().pull("notifications", Query.query(both)), NotificationHistory.class);
            }
        }
    }

    /** Each part for itself: one that fails must not keep the others from being deleted. */
    private static boolean attempt (String what, BooleanSupplier work) {
        try {
            return work.getAsBoolean();
        } catch (RuntimeException e) {
            log.error("Deleting an account: {} could not be done yet: {}", what, e.getClass().getSimpleName());
            return false;
        }
    }

    private Date now () {
        return Date.from(clock.instant());
    }

    private static Date in (long millis, Duration time) {
        return new Date(millis + time.toMillis());
    }

    private static Criteria user (String code) {
        return where("code").is(code);
    }
}
