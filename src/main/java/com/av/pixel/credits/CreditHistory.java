package com.av.pixel.credits;

import com.av.pixel.dao.Transactions;
import com.av.pixel.enums.OrderStatusEnum;
import com.av.pixel.enums.OrderTypeEnum;
import com.av.pixel.helper.UserTokenHelper;
import lombok.AllArgsConstructor;
import org.bson.types.ObjectId;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

import java.util.Date;

/** Rows in the list of what came in and went out. */
@Component
@AllArgsConstructor
public class CreditHistory {

    private static final String SOURCE = "SERVER";

    private final MongoTemplate mongoTemplate;

    /** @param key the same key never gives a second row */
    public void spent (String key, String userCode, int credits, int after, OrderTypeEnum type, String orderId) {
        writeOnce(key, row(userCode, credits, after + credits, after, type, orderId));
    }

    public void added (String key, String userCode, int credits, int after, OrderTypeEnum type, String orderId, String remarks) {
        writeOnce(key, row(userCode, credits, after - credits, after, type, orderId).setRemarks(remarks));
    }

    private static Transactions row (String userCode, int credits, int before, int after, OrderTypeEnum type, String orderId) {
        return new Transactions()
                .setUserCode(userCode)
                .setCreditsBefore(before)
                .setCreditsInvolved(credits)
                .setCreditsAfter(after)
                .setOrderType(type)
                .setOrderId(orderId)
                .setStatus(OrderStatusEnum.SUCCESS)
                .setSource(SOURCE)
                .setRetries(0);
    }

    private void writeOnce (String key, Transactions row) {
        // The id comes from the key, so the database itself refuses a second row
        row.setId(new ObjectId(UserTokenHelper.hash(key).substring(0, 24)));
        row.setCreated(new Date());
        row.setUpdated(row.getCreated());
        try {
            mongoTemplate.insert(row);
        } catch (DuplicateKeyException e) {
            // It is there from an earlier try.
        }
    }
}
