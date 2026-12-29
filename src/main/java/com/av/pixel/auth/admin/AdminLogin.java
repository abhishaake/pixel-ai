package com.av.pixel.auth.admin;

import com.av.pixel.accounts.ClientAddress;
import com.av.pixel.auth.identity.IdentityVerifier;
import com.av.pixel.content.AdminLog;
import com.av.pixel.exception.Error;
import com.av.pixel.helper.UserTokenHelper;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.annotation.Id;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Signing in on the admin page: email and password, then a code that comes by mail. Three wrong tries of either kind lock
 * the address, and only somebody on the server can open it again, see tools/admin-login.sh.
 */
@Component
@Slf4j
public class AdminLogin {

    static final int MOST_WRONG = 3;
    /** From one place, whatever address is typed. Keeps a stranger from filling the database and the processor. */
    static final int MOST_FROM_ONE_PLACE = 10;
    static final Duration WINDOW = Duration.ofHours(1);
    static final Duration CODE_LASTS = Duration.ofMinutes(10);
    static final int SHORTEST = 12;
    /** BCrypt does not look at more */
    static final int MOST_BYTES = 72;
    private static final int LONGEST_EMAIL = 254;
    private static final int MOST_EARLIER = 5;
    private static final Duration FORGET_STRANGERS = Duration.ofDays(30);
    private static final String ONE = "password";
    private static final SecureRandom RANDOM = new SecureRandom();

    /** The one password of the page. */
    @Document(collection = "admin_password")
    record Password (@Id String id, String hash, Date changed) {
    }

    /** @param id the hash of the address @param ends only for addresses that are not ours, which are counted alike */
    @Document(collection = "admin_tries")
    record Tries (@Id String id, int wrong, Boolean locked, Date ends) {
    }

    /**
     * @param id      the hash of what the browser keeps, so the code works only there
     * @param code    hashed together with that
     * @param earlier codes of mails before this one. They open nothing, but typing one is no wrong try
     */
    @Document(collection = "admin_codes")
    record SentCode (@Id String id, String email, String code, Date ends, List<String> earlier) {
    }

    private final MongoTemplate mongoTemplate;
    private final AdminPage page;
    private final AdminMail mail;
    private final AdminLog adminLog;
    private final Clock clock;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);
    /** Takes as long as the real one, so nobody can hear from the time whether an address is ours. */
    private final String nobodys = encoder.encode(UserTokenHelper.generateToken());
    /** One check keeps a whole processor for a part of a second. The live server has two, and the other one goes on answering the apps. */
    private final Semaphore checks = new Semaphore(1, true);
    private final Map<String, Integer> places = new HashMap<>();
    private Instant windowStart;

    @Autowired
    public AdminLogin (MongoTemplate mongoTemplate, AdminPage page, AdminMail mail, AdminLog adminLog) {
        this(mongoTemplate, page, mail, adminLog, Clock.systemUTC());
    }

    AdminLogin (MongoTemplate mongoTemplate, AdminPage page, AdminMail mail, AdminLog adminLog, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.page = page;
        this.mail = mail;
        this.adminLog = adminLog;
        this.clock = clock;
        this.windowStart = clock.instant();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void createIndexes () {
        try {
            for (Class<?> type : new Class<?>[]{Tries.class, SentCode.class}) {
                mongoTemplate.indexOps(type).ensureIndex(new Index("ends", Sort.Direction.ASC).named("ends_expires").expire(Duration.ZERO));
            }
            if (page.isOpenToTheWeb() && !hasPassword()) {
                log.warn("The admin page has no password yet, so nobody can sign in. Set one on this server with tools/admin-login.sh password");
            }
        } catch (Exception e) {
            log.error("[CRITICAL] Index could not be created for the sign-in of the admin page: {}", e.getMessage());
        }
    }

    public boolean hasPassword () {
        return mongoTemplate.exists(byId(ONE), Password.class);
    }

    /** Whether this browser was sent a code that still works, for a page that is opened again meanwhile. */
    public boolean isWaiting (String browser) {
        SentCode sent = browser == null ? null : mongoTemplate.findById(UserTokenHelper.hash(browser), SentCode.class);
        return sent != null && clock.instant().isBefore(sent.ends().toInstant());
    }

    /**
     * The first step. Sends a code when email and password are right.
     *
     * @param browser what this browser keeps, new for each sign-in
     * @param place   where the request comes from
     */
    public void password (String typedEmail, String password, String browser, String place) {
        countPlace(place);
        String email = StringUtils.left(IdentityVerifier.normalise(StringUtils.defaultString(typedEmail)), LONGEST_EMAIL);
        Password real = mongoTemplate.findById(ONE, Password.class);
        if (real == null) {
            forgetPlace(place);
            throw new Error(HttpStatus.CONFLICT, "No password has been set on the server yet");
        }
        boolean ours = !page.isLocal() && page.mayEnter(email);
        int wrong = take(email, ours);
        boolean right;
        try {
            right = matches(password, ours ? real.hash() : nobodys) && ours;
        } catch (Error e) {
            giveBack(email);
            throw e;
        }
        if (!right) {
            throw wrong(email, ours, wrong, "The email or the password is not right.");
        }
        giveBack(email);
        forgetPlace(place);
        String code = "%06d".formatted(RANDOM.nextInt(1_000_000));
        SentCode before = mongoTemplate.findById(UserTokenHelper.hash(browser), SentCode.class);
        List<String> earlier = before == null ? List.of()
                : Stream.concat(Stream.of(before.code()), before.earlier() == null ? Stream.empty() : before.earlier().stream()).limit(MOST_EARLIER).toList();
        SentCode sent = new SentCode(UserTokenHelper.hash(browser), email, hash(browser, code), Date.from(clock.instant().plus(CODE_LASTS)), earlier);
        mongoTemplate.save(sent);
        try {
            mail.send(email, "Your code for the Pixel AI admin page", "<p>Your code is</p><p style=\"font-size:28px;letter-spacing:4px\"><b>" + code
                    + "</b></p><p>It works for 10 minutes, only in the browser where you typed the password.</p>"
                    + "<p>Was it not you? Then somebody knows the password. Set a new one on the server: tools/admin-login.sh password</p>");
        } catch (RuntimeException e) {
            mongoTemplate.remove(byId(sent.id()), SentCode.class);
            throw e;
        }
    }

    /**
     * The second step.
     *
     * @return the email of who may come in
     */
    public String code (String typed, String browser, String place) {
        countPlace(place);
        SentCode sent = browser == null ? null : mongoTemplate.findById(UserTokenHelper.hash(browser), SentCode.class);
        if (sent == null || !clock.instant().isBefore(sent.ends().toInstant()) || !page.mayEnter(sent.email())) {
            throw new Error(HttpStatus.GONE, "This code is too old. Please begin again");
        }
        int wrong = take(sent.email(), true);
        String code = hash(browser, StringUtils.defaultString(typed).replaceAll("\\s", ""));
        if (!MessageDigest.isEqual(bytes(code), bytes(sent.code()))) {
            if (sent.earlier() != null && sent.earlier().contains(code)) {
                giveBack(sent.email());
                throw new Error(HttpStatus.CONFLICT, "This code is from an earlier mail. Please use the newest one");
            }
            throw wrong(sent.email(), true, wrong, "This is not the code from the mail.");
        }
        // Only one request gets it, also when two come at the same moment
        if (mongoTemplate.findAndRemove(Query.query(Criteria.where("_id").is(sent.id()).and("code").is(code)), SentCode.class) == null) {
            giveBack(sent.email());
            throw new Error(HttpStatus.GONE, "This code was used already. Please begin again");
        }
        forgetPlace(place);
        // Strangers begin at zero too. Otherwise the count would show which address signs in
        mongoTemplate.remove(Query.query(new Criteria().orOperator(Criteria.where("_id").is(UserTokenHelper.hash(sent.email())), Criteria.where("ends").exists(true))), Tries.class);
        return sent.email();
    }

    /** Only for somebody on the server. Ends all sessions and opens a lock. */
    public void setPassword (String password) {
        if (password == null || password.length() < SHORTEST) {
            throw new Error("The password needs at least " + SHORTEST + " characters");
        }
        if (bytes(password).length > MOST_BYTES) {
            throw new Error("The password is too long. The most are " + MOST_BYTES + " characters, fewer with special ones");
        }
        mongoTemplate.save(new Password(ONE, encoder.encode(password), Date.from(clock.instant())));
        mongoTemplate.remove(new Query(), SentCode.class);
        mongoTemplate.remove(new Query(), AdminSession.class);
        unlock();
        adminLog.write("set admin password", "everybody signed out");
    }

    /** Only for somebody on the server. */
    public void unlock () {
        mongoTemplate.remove(new Query(), Tries.class);
        synchronized (this) {
            places.clear();
        }
        adminLog.write("unlock admin page", "");
    }

    /**
     * Counted before anybody looks, and taken back when it was right, so many at once cannot slip through.
     *
     * @return which wrong try this would be
     */
    private int take (String email, boolean ours) {
        String id = UserTokenHelper.hash(email);
        Update first = new Update().setOnInsert("wrong", 0);
        try {
            mongoTemplate.upsert(byId(id), ours ? first.unset("ends") : first.setOnInsert("ends", Date.from(clock.instant().plus(FORGET_STRANGERS))), Tries.class);
        } catch (DuplicateKeyException e) {
            log.debug("Another request was faster");
        }
        Tries now = mongoTemplate.findAndModify(Query.query(Criteria.where("_id").is(id).and("wrong").lt(MOST_WRONG).and("locked").ne(true)),
                new Update().inc("wrong", 1), FindAndModifyOptions.options().returnNew(true), Tries.class);
        if (now == null) {
            throw locked();
        }
        return now.wrong();
    }

    private void giveBack (String email) {
        mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(UserTokenHelper.hash(email)).and("wrong").gt(0)), new Update().inc("wrong", -1), Tries.class);
    }

    private Error wrong (String email, boolean ours, int wrong, String text) {
        if (wrong < MOST_WRONG) {
            int left = MOST_WRONG - wrong;
            return new Error(HttpStatus.FORBIDDEN, text + " " + (left == 1 ? "1 try is" : left + " tries are") + " left before the sign-in is locked.");
        }
        mongoTemplate.updateFirst(byId(UserTokenHelper.hash(email)), Update.update("locked", true), Tries.class);
        if (ours) {
            log.warn("The sign-in to the admin page is locked after {} wrong tries", MOST_WRONG);
            adminLog.write("admin page locked", email);
            // Not waited for: the time would tell a stranger that the address is ours
            Thread.startVirtualThread(() -> tellLocked(email));
        }
        return locked();
    }

    private void tellLocked (String email) {
        try {
            mail.send(email, "The Pixel AI admin page is locked", "<p>Somebody typed a wrong password or code " + MOST_WRONG + " times. Nobody got in.</p>"
                    + "<p>To open it again, run this on the server: <b>tools/admin-login.sh unlock</b></p>");
        } catch (RuntimeException e) {
            log.error("The mail about the locked admin page did not go out: {}", e.getMessage());
        }
    }

    private static Error locked () {
        return new Error(HttpStatus.LOCKED, "The sign-in is locked after " + MOST_WRONG + " wrong tries. It can only be opened on the server: tools/admin-login.sh unlock");
    }

    private boolean matches (String password, String hash) {
        if (password == null || bytes(password).length > MOST_BYTES) {
            return false;
        }
        boolean mine = false;
        try {
            mine = checks.tryAcquire(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!mine) {
            throw new Error(HttpStatus.SERVICE_UNAVAILABLE, "Too much is going on right now. Please try again");
        }
        try {
            return encoder.matches(password, hash);
        } finally {
            checks.release();
        }
    }

    private synchronized void countPlace (String place) {
        if (!clock.instant().isBefore(windowStart.plus(WINDOW))) {
            windowStart = clock.instant();
            places.clear();
        }
        // One person can own the larger networks around an IPv6 address too. They may do twice and four times as much
        List<String> networks = ClientAddress.networks(place);
        for (int i = 0; i < networks.size(); i++) {
            if (places.getOrDefault(networks.get(i), 0) >= MOST_FROM_ONE_PLACE << i) {
                throw new Error(HttpStatus.TOO_MANY_REQUESTS, "Too many tries. Please try again in an hour");
            }
        }
        networks.forEach(network -> places.merge(network, 1, Integer::sum));
    }

    private synchronized void forgetPlace (String place) {
        ClientAddress.networks(place).forEach(network -> places.computeIfPresent(network, (key, count) -> count > 1 ? count - 1 : null));
    }

    private static String hash (String browser, String code) {
        return UserTokenHelper.hash(browser + ":" + code);
    }

    private static Query byId (String id) {
        return Query.query(Criteria.where("_id").is(id));
    }

    private static byte[] bytes (String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
