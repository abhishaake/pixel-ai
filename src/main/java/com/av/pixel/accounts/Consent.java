package com.av.pixel.accounts;

import com.av.pixel.dao.User;
import com.av.pixel.exception.Refusal;
import com.av.pixel.photos.PhotoService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.Date;

/** The permission to send photos to an AI company. */
@Component
public class Consent {

    private final MongoTemplate mongoTemplate;
    private final ObjectProvider<PhotoService> photos;
    private final int version;

    public Consent (MongoTemplate mongoTemplate, ObjectProvider<PhotoService> photos, @Value("${consent.version:2}") int version) {
        this.mongoTemplate = mongoTemplate;
        this.photos = photos;
        this.version = version;
    }

    /** Whether this user agreed to the text of today. */
    public boolean has (String userCode) {
        return mongoTemplate.exists(Query.query(user(userCode).and("consentVersion").is(version)), User.class);
    }

    /** Throws the refusal {@code consent} unless this user agreed to the text of today. */
    public void require (String userCode) {
        if (!has(userCode)) {
            throw missing();
        }
    }

    public void give (String userCode, Integer agreed) {
        if (agreed == null) {
            throw new Refusal(HttpStatus.BAD_REQUEST, "form", "Please try again.");
        }
        if (agreed != version) {
            throw missing();
        }
        // The first time counts, so a repeat does not move the date.
        mongoTemplate.updateFirst(Query.query(user(userCode).and("consentVersion").ne(version)),
                new Update().set("consentVersion", version).set("consentAt", new Date()), User.class);
    }

    public void withdraw (String userCode) {
        // First the permission, so no new photo can arrive while the old ones are deleted.
        mongoTemplate.updateFirst(Query.query(user(userCode)), new Update().unset("consentVersion").unset("consentAt"), User.class);
        photos.ifAvailable(service -> service.deleteUnused(userCode));
    }

    private Refusal missing () {
        return new Refusal(HttpStatus.FORBIDDEN, "consent", "Please agree first, then we can use your photo.").with("version", version);
    }

    private static Criteria user (String userCode) {
        return Criteria.where("code").is(userCode).and("deleted").is(false);
    }
}
