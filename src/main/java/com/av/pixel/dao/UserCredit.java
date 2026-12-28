package com.av.pixel.dao;

import com.av.pixel.dao.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.Date;
import java.util.List;

/** Never save a whole record: others change it at the same time. Use single steps such as in WalletMongo. */
@EqualsAndHashCode(callSuper = true)
@Data
@Document(collection = "user_credit")
@Accessors(chain = true)
public class UserCredit extends BaseEntity {

    public enum How { TAKEN, RETURNED }

    /** Credits set aside for a job */
    public record Hold (String job, int credits, Date at) {
    }

    /** What happened to a hold */
    public record Settled (String job, How how, int credits) {
    }

    String userCode;

    /** What can be spent now. Credits that are set aside are already taken off. */
    Integer available;

    Integer utilised;

    /** Empty on records from before 8.0 */
    List<Hold> holds;

    /** The last 200 */
    List<Settled> settled;

    /** On a guest that joined an account: where its credits went, and how many. Later ones go there too. */
    String movedTo;

    Integer movedCredits;

    public Hold holdOf (String job) {
        return holds == null ? null : holds.stream().filter(hold -> hold.job().equals(job)).findFirst().orElse(null);
    }

    public Settled settledOf (String job) {
        return settled == null ? null : settled.stream().filter(one -> one.job().equals(job)).findFirst().orElse(null);
    }
}
