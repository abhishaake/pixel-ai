package com.av.pixel.service.impl;

import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.dto.UserCreditDTO;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.exception.Error;
import com.av.pixel.helper.UserCreditHelper;
import com.av.pixel.mapper.UserCreditMap;
import com.av.pixel.repository.UserCreditRepository;
import com.av.pixel.service.SesEmailService;
import com.av.pixel.service.TransactionService;
import com.av.pixel.service.UserCreditService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.Date;


@Service
@Slf4j
@AllArgsConstructor
public class UserCreditServiceImpl implements UserCreditService {

    /** Grants already inside this balance. Written with the balance in one step. */
    private static final String APPLIED_GRANTS = "appliedGrants";
    private static final int KEPT_GRANTS = 200;

    private final UserCreditRepository userCreditRepository;
    private final MongoTemplate mongoTemplate;
    private final UserCreditHelper userCreditHelper;
    private final TransactionService transactionService;
    private final SesEmailService sesEmailService;

    @Override
    public UserCredit createNewUserCredit (User user) {
        return createNewUserCredit(user.getCode());
    }

    @Override
    public UserCredit createNewUserCredit (String userCode) {
        UserCredit existing = mongoTemplate.findOne(Query.query(balanceOf(userCode)), UserCredit.class);
        if (existing != null) {
            return existing;
        }
        Date now = new Date();
        Update startValues = new Update()
                .setOnInsert("available", startsWithNothing(userCode) ? 0 : userCreditHelper.getDefaultUserCredit())
                .setOnInsert("utilised", 0)
                .setOnInsert("created", now)
                .setOnInsert("updated", now);
        FindAndModifyOptions options = FindAndModifyOptions.options().upsert(true).returnNew(true);
        try {
            return mongoTemplate.findAndModify(Query.query(balanceOf(userCode)), startValues, options, UserCredit.class);
        } catch (DuplicateKeyException e) {
            // Another request made it at the same moment, so now it is there.
            return mongoTemplate.findAndModify(Query.query(balanceOf(userCode)), startValues, options, UserCredit.class);
        }
    }

    @Override
    public UserCreditDTO getUserCredit (User user) {
        UserCredit userCredit = userCreditRepository.findByUserCodeAndDeletedFalse(user.getCode()).orElse(null);

        return UserCreditMap.userCreditDTO(userCredit);
    }

    @Override
    public UserCreditDTO getUserCredit (String userCode) {
        UserCredit userCredit = userCreditRepository.findByUserCodeAndDeletedFalse(userCode).orElse(null);

        return UserCreditMap.userCreditDTO(userCredit);
    }

    @Override
    public UserCreditDTO debitUserCredit (String userCode, Integer used, OrderTypeEnum orderType, String source, String orderId) {
        // One step in the database, so two requests at the same time cannot undo each other or spend the same credits.
        // Credits set aside for a job are already taken off "available".
        UserCredit userCredit = mongoTemplate.findAndModify(Query.query(balanceOf(userCode).and("available").gte(used)),
                new Update().inc("available", -used).inc("utilised", used).set("updated", new Date()),
                FindAndModifyOptions.options().returnNew(true), UserCredit.class);
        if (userCredit == null) {
            throw new Error(HttpStatus.PAYMENT_REQUIRED, "Not enough credits");
        }

        transactionService.saveTransaction(userCode, userCredit.getAvailable() + used, used, userCredit.getAvailable(), orderType,
                orderId, null, OrderStatusEnum.SUCCESS, null, source, null);

        sesEmailService.sendMilestoneMail(userCode);

        return UserCreditMap.userCreditDTO(userCredit);
    }

    @Override
    public boolean addCreditsOnce (String userCode, int credits, String grantId) {
        createNewUserCredit(userCode);
        if (mongoTemplate.exists(Query.query(balanceOf(userCode).and(APPLIED_GRANTS).is(grantId)), UserCredit.class)) {
            return false;
        }
        // MongoDB cannot add to null, and somebody has paid for these credits.
        mongoTemplate.updateFirst(Query.query(balanceOf(userCode).and("available").is(null)), Update.update("available", 0), UserCredit.class);
        Update add = new Update()
                .inc("available", credits)
                .set("updated", new Date());
        add.push(APPLIED_GRANTS).slice(-KEPT_GRANTS).each(grantId);
        if (mongoTemplate.updateFirst(Query.query(balanceOf(userCode).and(APPLIED_GRANTS).ne(grantId).and("movedTo").is(null)), add, UserCredit.class)
                .getModifiedCount() == 1) {
            return true;
        }
        // A grant that is in here already moved with the rest. Only a new one goes on to the account.
        UserCredit moved = mongoTemplate.findOne(Query.query(balanceOf(userCode).and(APPLIED_GRANTS).ne(grantId).and("movedTo").ne(null)), UserCredit.class);
        return moved != null && addCreditsOnce(moved.getMovedTo(), credits, grantId);
    }

    /** Guests cost nothing to make. And nobody gets first credits again by deleting the account and coming back. */
    private boolean startsWithNothing (String userCode) {
        return mongoTemplate.exists(Query.query(Criteria.where("code").is(userCode)
                .orOperator(Criteria.where("guest").is(true), Criteria.where("noGift").is(true))), User.class);
    }

    private static Criteria balanceOf (String userCode) {
        return Criteria.where("userCode").is(userCode).and("deleted").is(false);
    }
}
