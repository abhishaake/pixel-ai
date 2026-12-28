package com.av.pixel.accounts;

import com.av.pixel.dao.User;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One person can have several user codes: that of the account, and those of the guests that joined it. */
@Component
public class Codes {

    private final MongoTemplate mongoTemplate;

    public Codes (MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    /** All codes of this person, the account first. The answer is the same for each of them, also after the account was deleted. */
    public List<String> of (String userCode) {
        User user = find(userCode);
        if (user != null && user.getJoinedTo() != null) {
            User account = find(user.getJoinedTo());
            // Until the account knows it, the join can still be called off
            if (account != null && account.getJoined() != null && account.getJoined().contains(userCode)) {
                user = account;
            }
        }
        List<String> codes = new ArrayList<>();
        codes.add(user == null ? userCode : user.getCode());
        if (user != null && user.getJoined() != null) {
            codes.addAll(user.getJoined());
        }
        return codes;
    }

    /** Each code of these people, also of the guests they were, and whose it is. For many at once. */
    public Map<String, String> owners (Collection<String> people) {
        Map<String, String> owners = new HashMap<>();
        people.forEach(code -> owners.put(code, code));
        mongoTemplate.find(Query.query(Criteria.where("code").in(people).and("joined.0").exists(true)), User.class)
                .forEach(user -> user.getJoined().forEach(guest -> owners.put(guest, user.getCode())));
        return owners;
    }

    /** Whether this code may start something new. A guest that joined an account may not, nor somebody who is leaving. */
    public boolean isOpen (String userCode) {
        return mongoTemplate.exists(Query.query(Criteria.where("code").is(userCode).and("deleted").is(false)
                .and("joinedTo").is(null).and("leaving").is(null)), User.class);
    }

    private User find (String userCode) {
        return mongoTemplate.findOne(Query.query(Criteria.where("code").is(userCode)), User.class);
    }
}
