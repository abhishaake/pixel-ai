package com.av.pixel.accounts;

import com.av.pixel.content.AdminLog;
import com.av.pixel.dao.User;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.Refusal;
import com.av.pixel.repository.UserRepository;
import lombok.AllArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.Date;
import java.util.List;

/** Shuts somebody out who misuses the app. What is there already stays: the Library, help, purchases and deleting the account. */
@Component
@AllArgsConstructor
public class StoppedUsers {

    private static final int LONGEST_REASON = 200;

    private final MongoTemplate mongoTemplate;
    private final UserRepository userRepository;
    private final Codes codes;
    private final AdminLog adminLog;

    /** Throws the refusal {@code stopped} when this person may not make anything new. */
    public void require (String userCode) {
        if (find(userCode) != null) {
            throw new Refusal(HttpStatus.FORBIDDEN, "stopped", "You can't make new things with this account. Write to us if you think this is a mistake.");
        }
    }

    /** @return null when this person is not stopped. A guest who was stopped stays stopped after signing in */
    public StoppedUser find (String userCode) {
        return find(mongoTemplate, codes.of(userCode));
    }

    /** @param family all codes of one person */
    public static StoppedUser find (MongoTemplate mongoTemplate, List<String> family) {
        return mongoTemplate.findOne(Query.query(Criteria.where("_id").in(family)), StoppedUser.class);
    }

    /** @param reason needed to stop somebody, and written into the record */
    public void change (String userCode, boolean stop, String reason) {
        String why = StringUtils.trimToEmpty(reason);
        if (stop && why.isEmpty() || why.length() > LONGEST_REASON) {
            throw new Error("reason must have 1 to " + LONGEST_REASON + " characters");
        }
        User user = userRepository.findByCodeAndDeletedFalse(codes.of(userCode).getFirst());
        if (user == null) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no such user");
        }
        if (stop) {
            mongoTemplate.save(new StoppedUser().setUserCode(user.getCode()).setReason(why).setAt(new Date()));
        } else if (mongoTemplate.remove(of(userCode), StoppedUser.class).getDeletedCount() == 0) {
            return;
        }
        adminLog.write(stop ? "stop user" : "allow user", user.getCode() + (why.isEmpty() ? "" : ": " + why));
    }

    private Query of (String userCode) {
        return Query.query(Criteria.where("_id").in(codes.of(userCode)));
    }
}
