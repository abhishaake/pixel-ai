package com.av.pixel.notices;

import com.av.pixel.accounts.Codes;
import com.av.pixel.dao.UserToken;
import com.av.pixel.exception.AuthenticationException;
import com.av.pixel.exception.Refusal;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.request.v2.DeviceRequest;
import org.apache.commons.lang3.StringUtils;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static org.springframework.data.mongodb.core.query.Criteria.where;

/**
 * The phones that may get messages. A phone counts only while its session is alive, so signing out, joining an account
 * and deleting one end its messages without anybody having to think of it.
 */
@Component
public class Devices {

    static final int MOST = 10;
    static final int BATCH = 1000;
    private static final String TOKEN = "[0-9a-f]{64,200}";
    private static final String SMALL_WORD = "[A-Za-z0-9.+_-]{1,30}";

    private final MongoTemplate mongoTemplate;
    private final Codes codes;
    private final Outbox outbox;
    private final Notices notices;
    private final Clock clock;

    @Autowired
    public Devices (MongoTemplate mongoTemplate, Codes codes, Outbox outbox, Notices notices) {
        this(mongoTemplate, codes, outbox, notices, Clock.systemUTC());
    }

    Devices (MongoTemplate mongoTemplate, Codes codes, Outbox outbox, Notices notices, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.codes = codes;
        this.outbox = outbox;
        this.notices = notices;
        this.clock = clock;
    }

    /**
     * What the app needs to know about messages.
     *
     * @param push     whether this server sends any
     * @param work     whether this phone gets those about finished items
     * @param ideas    whether this phone gets those about new effects
     * @param offers   whether this phone gets those about lower prices too
     * @param nextIdea no idea and no reminder may come before this moment, or null
     * @param code     of the user, so that somebody can tell it to us
     */
    public record View (boolean push, boolean work, boolean ideas, boolean offers, Long nextIdea, String code) {
    }

    /** One write names the user and the session, so a phone belongs to whoever sent it last. */
    public View save (String userCode, String accessToken, DeviceRequest request) {
        if (request.getToken() == null || !request.getToken().matches(TOKEN)) {
            throw noToken();
        }
        ObjectId session = session(accessToken);
        if (session == null) {
            throw new AuthenticationException();
        }
        Date now = now();
        boolean isWork = Boolean.TRUE.equals(request.getWork());
        boolean isIdeas = Boolean.TRUE.equals(request.getIdeas());
        boolean isOffers = isIdeas && Boolean.TRUE.equals(request.getOffers());
        Update change = new Update().set("userCode", userCode).set("session", session).set("sandbox", Boolean.TRUE.equals(request.getSandbox()))
                .set("work", isWork).set("at", now).set("seenAt", now);
        put(change, "zone", zone(request.getZone()));
        put(change, "lang", smallWord(request.getLang()));
        put(change, "version", smallWord(request.getVersion()));
        put(change, "ideas", isIdeas ? true : null);
        put(change, "offers", isOffers ? true : null);
        put(change, "planned", request.getPlanned() == null ? null : new Date(request.getPlanned()));
        List<String> family = codes.of(userCode);
        // Before the write, because it is the switch that counts and not each time the app says that it is on
        boolean isNewIdeas = isIdeas && !mongoTemplate.exists(Query.query(where("userCode").in(family).and("ideas").is(true)
                .orOperator(where("_id").is(request.getToken()), where("session").is(session))), Device.class);
        Query phone = Query.query(where("_id").is(request.getToken()));
        try {
            mongoTemplate.upsert(phone, change, Device.class);
        } catch (DuplicateKeyException e) {
            // Two requests of a new phone at the same moment
            mongoTemplate.upsert(phone, change, Device.class);
        }
        // Apple gave this phone a new address. The old one can still work for a while
        mongoTemplate.remove(Query.query(where("session").is(session).and("_id").ne(request.getToken()).and("at").lt(now)), Device.class);
        removeOldest(family);
        if (isNewIdeas) {
            Ideas.startAgain(mongoTemplate, family);
        }
        if (isWork) {
            outbox.phoneCame(family);
            if (notices.isOn()) {
                notices.wake();
            }
        }
        return new View(notices.isOn(), isWork, isIdeas, isOffers, nextIdea(family), userCode);
    }

    public View read (String userCode, String accessToken) {
        ObjectId session = session(accessToken);
        Query mine = Query.query(where("session").is(session));
        if (session != null) {
            mongoTemplate.updateMulti(mine, Update.update("seenAt", now()), Device.class);
        }
        Device phone = session == null ? null : mongoTemplate.findOne(mine.with(Sort.by(Sort.Direction.DESC, "at")), Device.class);
        return new View(notices.isOn(), phone != null && phone.isWork(), phone != null && Boolean.TRUE.equals(phone.getIdeas()),
                phone != null && Boolean.TRUE.equals(phone.getOffers()), nextIdea(codes.of(userCode)), userCode);
    }

    /** This phone wants nothing any more. */
    public void delete (String accessToken) {
        ObjectId session = session(accessToken);
        if (session != null) {
            mongoTemplate.remove(Query.query(where("session").is(session)), Device.class);
        }
    }

    /** Phones of this person that want to hear about finished items and are still signed in. */
    List<Device> forWork (Collection<String> family) {
        return living(where("userCode").in(family).and("work").is(true));
    }

    /** Only those whose session is alive, the one used last first. */
    public List<Device> living (Criteria which) {
        return signedIn(mongoTemplate.find(Query.query(which).with(Sort.by(Sort.Direction.DESC, "seenAt")), Device.class));
    }

    /** The same for very many phones, in any order. Never holds all of them. */
    public void eachLiving (Criteria which, Consumer<Device> each) {
        List<Device> some;
        String last = "";
        do {
            some = part(which, last);
            signedIn(some).forEach(each);
            last = some.isEmpty() ? "" : some.getLast().getId();
        } while (some.size() == BATCH);
    }

    /**
     * Some of many phones, also those that are signed out.
     *
     * @param last the id of the last one of the part before, or ""
     * @return at most {@link #BATCH}. Less means that there are no more
     */
    List<Device> part (Criteria which, String last) {
        Criteria next = new Criteria().andOperator(which, where("_id").gt(last));
        return mongoTemplate.find(Query.query(next).with(Sort.by("_id")).limit(BATCH), Device.class);
    }

    /** Those whose session is alive, in the same order. */
    List<Device> signedIn (List<Device> all) {
        Set<ObjectId> sessions = new HashSet<>();
        for (int from = 0; from < all.size(); from += BATCH) {
            Criteria alive = where("_id").in(all.subList(from, Math.min(from + BATCH, all.size())).stream().map(Device::getSession).toList())
                    .and("expired").is(false).and("deleted").is(false).and("validity").gt(clock.millis());
            sessions.addAll(mongoTemplate.findDistinct(Query.query(alive), "_id", UserToken.class, ObjectId.class));
        }
        return all.stream().filter(phone -> sessions.contains(phone.getSession())).toList();
    }

    /**
     * Apple says that this phone is gone. When its app named it again in the meantime, it stays.
     *
     * @param since when it was gone, or null when Apple does not say
     * @return whether it is gone
     */
    boolean gone (Device phone, Date since) {
        if (since == null || phone.getAt().before(since)) {
            mongoTemplate.remove(Query.query(where("_id").is(phone.getId()).and("at").is(phone.getAt())), Device.class);
        }
        return !mongoTemplate.exists(Query.query(where("_id").is(phone.getId())), Device.class);
    }

    private void removeOldest (List<String> family) {
        Query mine = Query.query(where("userCode").in(family)).with(Sort.by(Sort.Direction.DESC, "seenAt")).skip(MOST);
        for (Device phone : mongoTemplate.find(mine, Device.class)) {
            mongoTemplate.remove(Query.query(where("_id").is(phone.getId()).and("at").is(phone.getAt())), Device.class);
        }
    }

    /** Also what somebody got as a guest counts. */
    private Long nextIdea (List<String> family) {
        IdeaPerson person = mongoTemplate.findOne(Query.query(where("_id").in(family).and("next").gt(now())).with(Sort.by(Sort.Direction.DESC, "next")), IdeaPerson.class);
        return person == null ? null : person.getNext().getTime();
    }

    /** The record of this session. Older ones hold the token itself. */
    private ObjectId session (String accessToken) {
        if (StringUtils.isBlank(accessToken)) {
            return null;
        }
        UserToken session = mongoTemplate.findOne(Query.query(living("tokenHash", UserTokenHelper.hash(accessToken))), UserToken.class);
        if (session == null) {
            session = mongoTemplate.findOne(Query.query(living("accessToken", accessToken)), UserToken.class);
        }
        return session == null ? null : session.getId();
    }

    private static Criteria living (String field, String value) {
        return where(field).is(value).and("expired").is(false).and("deleted").is(false);
    }

    private static String zone (String name) {
        try {
            return name == null || name.length() > 60 ? null : ZoneId.of(name).getId();
        } catch (DateTimeException e) {
            return null;
        }
    }

    private static String smallWord (String text) {
        return text != null && text.matches(SMALL_WORD) ? text : null;
    }

    private static void put (Update change, String field, Object value) {
        if (value == null) {
            change.unset(field);
        } else {
            change.set(field, value);
        }
    }

    static Refusal noToken () {
        return new Refusal(HttpStatus.BAD_REQUEST, "token", "Messages can't be turned on right now. Please try again later.");
    }

    private Date now () {
        return Date.from(clock.instant());
    }
}
