package com.av.pixel.friends;

import com.apple.itunes.storekit.model.Environment;
import com.apple.itunes.storekit.model.JWSTransactionDecodedPayload;
import com.apple.itunes.storekit.verification.VerificationException;
import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.Identities;
import com.av.pixel.accounts.MeView;
import com.av.pixel.apple.AppStoreService;
import com.av.pixel.credits.Gifts;
import com.av.pixel.dao.CreditClaim;
import com.av.pixel.dao.User;
import com.av.pixel.exception.AuthenticationException;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.Refusal;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.notices.Features;
import com.av.pixel.payments.AppleTransactionVerifier;
import com.av.pixel.payments.DeviceCheck;
import com.av.pixel.payments.DeviceCheck.Bit;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * Bring a friend: both get credits a week after the friend's first purchase, when Apple still knows it as paid. Off
 * until {@link Features} says otherwise. Whoever came before it was switched off still gets what we promised.
 */
@Component
@Slf4j
public class Friends {

    static final int CREDITS = 45;
    static final int MOST = 10;
    static final Duration NEW = Duration.ofDays(7);
    /** Most people who want their money back ask for it in the first days. */
    static final Duration WAIT = Duration.ofDays(7);
    static final Duration ASK_AGAIN = Duration.ofDays(1);
    /** Without vowels no code is a word, and none of these looks like another one. */
    static final String LETTERS = "BCDFGHJKMNPQRSTVWXYZ";
    static final int LENGTH = 8;

    private static final String REASON = "Bring a friend";
    private static final String APPLE = "APPLE:";
    private static final int TRIES = 5;
    private static final int BATCH = 500;
    private static final int PAY_AT_ONCE = 100;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final MongoTemplate mongoTemplate;
    private final Features features;
    private final Codes codes;
    private final DeviceCheck deviceCheck;
    private final AppStoreService appStore;
    private final AppleTransactionVerifier verifier;
    private final Gifts gifts;
    private final Clock clock;

    @Autowired
    public Friends (MongoTemplate mongoTemplate, Features features, Codes codes, DeviceCheck deviceCheck, AppStoreService appStore,
                    AppleTransactionVerifier verifier, Gifts gifts) {
        this(mongoTemplate, features, codes, deviceCheck, appStore, verifier, gifts, Clock.systemUTC());
    }

    Friends (MongoTemplate mongoTemplate, Features features, Codes codes, DeviceCheck deviceCheck, AppStoreService appStore,
             AppleTransactionVerifier verifier, Gifts gifts, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.features = features;
        this.codes = codes;
        this.deviceCheck = deviceCheck;
        this.appStore = appStore;
        this.verifier = verifier;
        this.gifts = gifts;
        this.clock = clock;
    }

    /**
     * What the app shows. Only {@code on} while it is switched off.
     *
     * @param code     what this user can give to others, or null for a guest
     * @param invited  friends who bought something, at most {@code most}
     * @param mayEnter whether this user can still enter the code of somebody else
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record View (boolean on, String code, Integer credits, Integer invited, Integer most, Boolean mayEnter) {
    }

    // ---- What the app asks

    public View read (String userCode) {
        if (!features.now().isFriend()) {
            return new View(false, null, null, null, null, null);
        }
        List<String> family = codes.of(userCode);
        long invited = mongoTemplate.count(Query.query(where("inviter").in(family).and("state").in(Friend.BOUGHT, Friend.PAID)), Friend.class);
        User user = user(family.getFirst());
        boolean isSignedIn = user != null && !isGuest(user);
        // A guest can still become the same person as the one who comes with the code
        return new View(true, isSignedIn ? code(family.getFirst()) : null, CREDITS, (int) Math.min(MOST, invited), MOST,
                isSignedIn && !hasUsed(used(family)) && isNew(user, family));
    }

    /** @param device a token of DeviceCheck */
    public View enter (String userCode, String code, String device) {
        if (!features.now().isFriend()) {
            throw new Refusal(HttpStatus.NOT_FOUND, "off", "This is not available right now.");
        }
        List<String> family = codes.of(userCode);
        User user = user(family.getFirst());
        if (user == null || !codes.isOpen(family.getFirst())) {
            throw new AuthenticationException();
        }
        if (isGuest(user)) {
            throw no("signin", "Please sign in first.");
        }
        String wanted = StringUtils.trimToEmpty(code).toUpperCase();
        FriendCode known = mongoTemplate.findById(wanted, FriendCode.class);
        String inviter = known == null ? null : codes.of(known.getUserCode()).getFirst();
        Friend before = used(family);
        if (before != null) {
            if (inviter == null || !inviter.equals(codes.of(before.getInviter()).getFirst())) {
                throw used();
            }
            if (hasUsed(before)) {
                // The answer to the first request got lost
                return read(userCode);
            }
        }
        if (!isNew(user, family)) {
            throw no("late", "A code works in the first 7 days of a new account.");
        }
        if (inviter == null || !codes.isOpen(inviter)) {
            throw no("code", "We don’t know this code.");
        }
        if (family.contains(inviter)) {
            throw no("own", "This is your own code.");
        }
        Friend friend = before != null ? before : begin(user.getCode(), family, inviter, device);
        if (!hasUsed(friend)) {
            if (StringUtils.isBlank(device) || !deviceCheck.markFriend(device)) {
                throw later();
            }
            change(friend, Friend.MARKING, Update.update("state", Friend.WAITING));
        }
        return read(userCode);
    }

    /** Written down before the phone is marked, or a second try would be refused because of our own mark. */
    private Friend begin (String userCode, List<String> family, String inviter, String device) {
        // Then the first mark on the phone is our own, and it keeps everybody else from using a code there
        boolean isOurs = mongoTemplate.exists(Query.query(where("code").in(family).and("freeDevice").is(true)), User.class);
        boolean canAsk = StringUtils.isNotBlank(device) && deviceCheck.isOn();
        List<Bit> bits = canAsk ? List.of(isOurs ? Bit.NEW : deviceCheck.ask(device), deviceCheck.askFriend(device)) : List.of(Bit.UNKNOWN);
        if (bits.contains(Bit.USED)) {
            // Perhaps by another request of this person at the same moment
            throw used(family) != null ? used() : no("phone", "This phone had Pixel AI before.");
        }
        if (!isOurs && bits.contains(Bit.UNKNOWN)) {
            throw later();
        }
        try {
            return mongoTemplate.insert(new Friend().setId(userCode).setUserCode(userCode).setInviter(inviter).setAt(now())
                    .setState(isOurs ? Friend.WAITING : Friend.MARKING));
        } catch (DuplicateKeyException e) {
            throw used();
        }
    }

    private static boolean hasUsed (Friend friend) {
        return friend != null && !Friend.MARKING.equals(friend.getState());
    }

    /** Signed in for the first time in the last days, and never bought anything. */
    private boolean isNew (User user, List<String> family) {
        return user.getCreated() != null && !user.getCreated().before(Date.from(clock.instant().minus(NEW)))
                && !Boolean.TRUE.equals(user.getNoGift()) && !Identities.hasLeft(mongoTemplate, user) && !MeView.hasPaid(mongoTemplate, family);
    }

    private static boolean isGuest (User user) {
        return Boolean.TRUE.equals(user.getGuest());
    }

    private Friend used (List<String> family) {
        return mongoTemplate.findOne(Query.query(where("_id").in(family)), Friend.class);
    }

    /** The code of this user, made when it is needed for the first time. */
    private String code (String userCode) {
        for (int i = 0; i < TRIES; i++) {
            FriendCode mine = mongoTemplate.findOne(Query.query(where("userCode").is(userCode)), FriendCode.class);
            if (mine != null) {
                return mine.getId();
            }
            StringBuilder code = new StringBuilder();
            RANDOM.ints(LENGTH, 0, LETTERS.length()).forEach(at -> code.append(LETTERS.charAt(at)));
            try {
                return mongoTemplate.insert(new FriendCode().setId(code.toString()).setUserCode(userCode)).getId();
            } catch (DuplicateKeyException e) {
                // Another request made it at the same moment, or somebody else has this one
            }
        }
        throw new IllegalStateException("no code for a friend could be made");
    }

    // ---- Paying

    // fixedRate, because all fixedDelay jobs share one thread here. Not in NoticeWorker, which waits for a key and for Apple's answers
    @Scheduled(fixedRate = 60_000, initialDelay = 45_000)
    public void look () {
        try {
            findPurchases();
            pay();
        } catch (RuntimeException e) {
            log.error("The credits for friends could not be looked at: {}", e.getClass().getSimpleName());
        }
    }

    private void findPurchases () {
        String last = "";
        List<Friend> some;
        do {
            some = mongoTemplate.find(Query.query(where("state").is(Friend.WAITING).and("_id").gt(last)).with(Sort.by("_id")).limit(BATCH), Friend.class);
            if (some.isEmpty()) {
                return;
            }
            last = some.getLast().getId();
            Map<String, String> people = codes.owners(some.stream().map(Friend::getId).toList());
            Map<String, List<CreditClaim>> bought = new HashMap<>();
            Criteria purchases = where("userCode").in(people.keySet()).and("_id").regex("^" + APPLE).and("creditedAt").ne(null);
            mongoTemplate.find(Query.query(purchases), CreditClaim.class)
                    .forEach(claim -> bought.computeIfAbsent(people.get(claim.getUserCode()), key -> new ArrayList<>()).add(claim));
            for (Friend friend : some) {
                bought.getOrDefault(friend.getId(), List.of()).stream().filter(claim -> claim.getCreditedAt().after(friend.getAt()))
                        .min(Comparator.comparing(CreditClaim::getCreditedAt)).ifPresent(claim -> change(friend, Friend.WAITING, new Update().set("state", Friend.BOUGHT)
                                .set("claim", claim.getId()).set("payAt", Date.from(claim.getCreditedAt().toInstant().plus(WAIT)))));
            }
        } while (some.size() == BATCH);
    }

    private void pay () {
        for (int i = 0; i < PAY_AT_ONCE; i++) {
            // Until tomorrow nobody else looks at it. That is also the next try when Apple does not answer or this server stops
            Friend friend = mongoTemplate.findAndModify(Query.query(where("state").is(Friend.BOUGHT).and("payAt").lte(now())).with(Sort.by("payAt")),
                    Update.update("payAt", Date.from(clock.instant().plus(ASK_AGAIN))), FindAndModifyOptions.options().returnNew(true), Friend.class);
            if (friend == null) {
                return;
            }
            try {
                pay(friend);
            } catch (RuntimeException e) {
                log.error("[CRITICAL] The credits for bringing {} could not be given. It is tried again tomorrow: {}", friend.getId(), e.getClass().getSimpleName());
            }
        }
    }

    private void pay (Friend friend) {
        JWSTransactionDecodedPayload purchase = ask(StringUtils.removeStart(friend.getClaim(), APPLE));
        if (purchase == null) {
            log.warn("Apple did not say whether the purchase of {} still counts. It is asked again tomorrow", friend.getId());
            return;
        }
        String inviter = codes.of(friend.getInviter()).getFirst();
        String why = !Environment.PRODUCTION.equals(purchase.getEnvironment()) ? "test" : purchase.getRevocationDate() != null ? "refund"
                : !codes.isOpen(friend.getId()) ? "gone" : codes.of(friend.getId()).getFirst().equals(inviter) ? "own" : null;
        if (why != null) {
            change(friend, Friend.BOUGHT, new Update().set("state", Friend.REFUSED).set("why", why).unset("payAt"));
            return;
        }
        // Each gift has an id of its own, so all of this can be repeated
        String print = UserTokenHelper.hash(friend.getId()).substring(0, 32);
        give(friend.getId(), "friend-" + print);
        if (inviter != null && codes.isOpen(inviter) && isOneOfTheFirst(print, inviter)) {
            give(inviter, "inviter-" + print);
        }
        change(friend, Friend.BOUGHT, new Update().set("state", Friend.PAID).unset("payAt"));
    }

    /** @return null when there is no clear answer */
    private JWSTransactionDecodedPayload ask (String transaction) {
        Optional<String> signed = appStore.fetchSignedTransaction(transaction);
        if (signed.isEmpty()) {
            return null;
        }
        try {
            JWSTransactionDecodedPayload purchase = verifier.verify(signed.get());
            return transaction.equals(purchase.getTransactionId()) ? purchase : null;
        } catch (VerificationException | RuntimeException e) {
            return null;
        }
    }

    private void give (String userCode, String id) {
        try {
            gifts.give(userCode, id, CREDITS, REASON);
        } catch (Refusal e) {
            // It was given before, to the guest that this person was then
            log.info("Gift {} was given before", id);
        } catch (Error e) {
            if (e.getHttpStatus() != HttpStatus.NOT_FOUND) {
                throw e;
            }
            log.info("Nobody is there any more for gift {}", id);
        }
    }

    /** Takes one of the ten places of this person in one step, so two servers never give eleven. */
    private boolean isOneOfTheFirst (String friend, String inviter) {
        String mine = code(inviter);
        List<FriendCode> others = mongoTemplate.find(Query.query(where("userCode").in(codes.of(inviter)).and("_id").ne(mine)), FriendCode.class);
        if (others.stream().anyMatch(other -> other.getPaid().contains(friend))) {
            return true;
        }
        int places = MOST - others.stream().mapToInt(other -> other.getPaid().size()).sum();
        if (places > 0) {
            mongoTemplate.updateFirst(Query.query(where("_id").is(mine).and("paid").ne(friend).and("paid." + (places - 1)).exists(false)),
                    new Update().push("paid", friend), FriendCode.class);
        }
        return mongoTemplate.exists(Query.query(where("_id").is(mine).and("paid").is(friend)), FriendCode.class);
    }

    private void change (Friend friend, String from, Update change) {
        mongoTemplate.updateFirst(Query.query(where("_id").is(friend.getId()).and("state").is(from)), change, Friend.class);
    }

    private User user (String userCode) {
        return mongoTemplate.findOne(Query.query(where("code").is(userCode)), User.class);
    }

    private static Refusal later () {
        return new Refusal(HttpStatus.SERVICE_UNAVAILABLE, "later", "This is not possible right now. Please try again later.");
    }

    private static Refusal used () {
        return no("used", "You have used a code already.");
    }

    private static Refusal no (String code, String text) {
        return new Refusal(HttpStatus.CONFLICT, code, text);
    }

    private Date now () {
        return Date.from(clock.instant());
    }
}
