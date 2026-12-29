package com.av.pixel.accounts;

import com.av.pixel.auth.identity.VerifiedIdentity;
import com.av.pixel.auth.identity.VerifiedIdentity.Provider;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserToken;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.repository.UserRepository;
import lombok.AllArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.bson.types.ObjectId;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Collation;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Date;
import java.util.List;

/** Which account belongs to a person that Apple or Google confirmed. For old and new apps. */
@Component
@AllArgsConstructor
public class Identities {

    /** Small and capital letters are the same. The index has it too, or it would not be used. */
    static final Collation ANY_CASE = Collation.of("en").strength(Collation.ComparisonLevel.secondary());

    private final MongoTemplate mongoTemplate;
    private final UserRepository userRepository;

    /** @return null when there is none, or when the account with this email belongs to somebody else of the same provider */
    public User find (VerifiedIdentity identity) {
        User user = bySubject(identity);
        if (user != null) {
            mongoTemplate.updateFirst(Query.query(living(user).and("provider").ne(identity.provider().name())),
                    Update.update("provider", identity.provider().name()), User.class);
            return user;
        }
        user = byEmail(identity.email());
        return user == null || subject(user, identity.provider()) != null ? null : link(user, identity);
    }

    /** Whether the account with this email belongs to somebody else of the same provider */
    public boolean isTaken (VerifiedIdentity identity) {
        User user = byEmail(identity.email());
        String owner = user == null ? null : subject(user, identity.provider());
        return owner != null && !owner.equals(identity.subject());
    }

    /** The field that holds this provider's id for the person */
    static String field (Provider provider) {
        return provider == Provider.APPLE ? "appleSubject" : "googleSubject";
    }

    static String subject (User user, Provider provider) {
        return StringUtils.trimToNull(provider == Provider.APPLE ? user.getAppleSubject() : user.getGoogleSubject());
    }

    /**
     * Servers before 8.0 believed any email an app sent. So whoever is signed in to this account now may be a stranger,
     * and all those sessions end before the account gets its first confirmed owner.
     */
    private User link (User user, VerifiedIdentity identity) {
        Query earlier = Query.query(Criteria.where("userCode").is(user.getCode()).and("expired").ne(true));
        List<ObjectId> sessions = mongoTemplate.findDistinct(earlier, "_id", UserToken.class, ObjectId.class);
        Query unlinked = Query.query(living(user).and(field(identity.provider())).in(null, ""));
        // If somebody linked it in the meantime, the newest of these sessions may be theirs
        if (mongoTemplate.exists(unlinked, User.class)) {
            mongoTemplate.updateMulti(Query.query(Criteria.where("_id").in(sessions)),
                    Update.update("expired", true).unset("authToken"), UserToken.class);
            try {
                mongoTemplate.updateFirst(unlinked, Update.update(field(identity.provider()), identity.subject())
                        .set("provider", identity.provider().name()), User.class);
            } catch (DuplicateKeyException e) {
                // Another account got this person at the same moment
            }
        }
        return bySubject(identity);
    }

    private User bySubject (VerifiedIdentity identity) {
        return identity.provider() == Provider.APPLE ? userRepository.findFirstByAppleSubjectAndDeletedFalse(identity.subject())
                : userRepository.findFirstByGoogleSubjectAndDeletedFalse(identity.subject());
    }

    private User byEmail (String email) {
        if (StringUtils.isBlank(email)) {
            return null;
        }
        Query query = Query.query(Criteria.where("email").is(email).and("guest").ne(true).and("deleted").is(false))
                .with(Sort.by("created")).collation(ANY_CASE);
        // The database also takes letters that only look the same
        return mongoTemplate.find(query, User.class).stream().filter(user -> email.equalsIgnoreCase(user.getEmail())).findFirst().orElse(null);
    }

    private static Criteria living (User user) {
        return Criteria.where("code").is(user.getCode()).and("deleted").is(false);
    }

    /**
     * Before an account is deleted. Otherwise somebody could get first credits again and again.
     *
     * @param stopped why this person may make nothing new, or null
     */
    void rememberLeft (User user, Date now, String stopped) {
        for (Provider provider : Provider.values()) {
            String subject = subject(user, provider);
            if (subject != null) {
                mongoTemplate.save(new LeftIdentity().setId(fingerprint(provider, subject)).setAt(now).setStopped(stopped));
            }
        }
    }

    /** For a new account of somebody who was stopped and then deleted the old one. An admin can allow it as always. */
    public void stopAgain (VerifiedIdentity identity, String userCode) {
        LeftIdentity left = mongoTemplate.findById(fingerprint(identity.provider(), identity.subject()), LeftIdentity.class);
        if (left != null && left.getStopped() != null) {
            mongoTemplate.save(new StoppedUser().setUserCode(userCode).setReason(left.getStopped()).setAt(left.getAt()));
        }
    }

    public boolean hasLeft (VerifiedIdentity identity) {
        return mongoTemplate.exists(Query.query(Criteria.where("_id").is(fingerprint(identity.provider(), identity.subject()))), LeftIdentity.class);
    }

    /** Whether the person behind this account deleted one before. */
    public static boolean hasLeft (MongoTemplate mongoTemplate, User user) {
        return mongoTemplate.exists(Query.query(Criteria.where("_id").in(fingerprints(user))), LeftIdentity.class);
    }

    /** Whether the person behind this account deleted one after this moment. */
    public static boolean hasLeftSince (MongoTemplate mongoTemplate, User user, Date since) {
        return mongoTemplate.exists(Query.query(Criteria.where("_id").in(fingerprints(user)).and("at").gt(since)), LeftIdentity.class);
    }

    private static List<String> fingerprints (User user) {
        return Arrays.stream(Provider.values()).filter(provider -> subject(user, provider) != null)
                .map(provider -> fingerprint(provider, subject(user, provider))).toList();
    }

    private static String fingerprint (Provider provider, String subject) {
        return UserTokenHelper.hash(provider + ":" + subject);
    }
}
