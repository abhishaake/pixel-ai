package com.av.pixel.credits;

import com.av.pixel.accounts.Codes;
import com.av.pixel.auth.admin.AdminCaller;
import com.av.pixel.content.AdminLogEntry;
import com.av.pixel.credits.Wallet.Balance;
import com.av.pixel.dao.CreditClaim;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.Refusal;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.service.UserCreditService;
import lombok.AllArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.List;
import java.util.regex.Pattern;

/** Credits we give by hand. One id gives them once, to one user. */
@Service
@AllArgsConstructor
public class Gifts {

    static final int MOST = 5000;
    private static final int LONGEST_REASON = 200;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final MongoTemplate mongoTemplate;
    private final UserRepository userRepository;
    private final UserCreditService userCredits;
    private final CreditHistory history;
    private final Wallet wallet;
    private final Codes codes;

    /** @param userCode also that of a guest who signed in since. Then the account gets them */
    public Balance give (String userCode, String id, Integer credits, String reason) {
        if (id == null || !ID.matcher(id).matches()) {
            throw new Error("id must be 1 to 64 letters, digits, - or _");
        }
        if (credits == null || credits < 1 || credits > MOST) {
            throw new Error("credits must be between 1 and " + MOST);
        }
        if (StringUtils.isBlank(reason) || reason.length() > LONGEST_REASON) {
            throw new Error("reason must have 1 to " + LONGEST_REASON + " characters");
        }
        // A guest who signed in since has the credits in the account, and so the history must be there too
        List<String> person = codes.of(userCode);
        String account = person.getFirst();
        if (userRepository.findByCodeAndDeletedFalse(account) == null) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no such user");
        }

        String key = "gift:" + id;
        CreditClaim claim = createOrFind(new CreditClaim().setId(key).setUserCode(account).setCredits(credits).setCreated(new Date()));
        if (!person.contains(claim.getUserCode()) || !credits.equals(claim.getCredits())) {
            throw new Refusal(HttpStatus.CONFLICT, "different", "This id was already used for another gift");
        }
        if (claim.getCreditedAt() == null) {
            // With the code of the first try, because only that balance knows whether it arrived
            userCredits.addCreditsOnce(claim.getUserCode(), credits, key);
            history.added(key, account, credits, wallet.balance(account).credits(), OrderTypeEnum.GIFT, key, reason);
            writeAdminLog(key, account, credits, reason);
            mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(key)), Update.update("creditedAt", new Date()), CreditClaim.class);
        }
        return wallet.balance(account);
    }

    private CreditClaim createOrFind (CreditClaim claim) {
        try {
            return mongoTemplate.insert(claim);
        } catch (DuplicateKeyException e) {
            return mongoTemplate.findById(claim.getId(), CreditClaim.class);
        }
    }

    /** Not through AdminLog, because a repeat after a crash must not write a second line. */
    private void writeAdminLog (String key, String userCode, int credits, String reason) {
        try {
            mongoTemplate.insert(new AdminLogEntry().setId(key).setAt(new Date()).setWho(AdminCaller.who()).setAction("gift")
                    .setDetail(userCode + " +" + credits + " (" + key + "): " + reason));
        } catch (DuplicateKeyException e) {
            // It is there from an earlier try.
        }
    }
}
