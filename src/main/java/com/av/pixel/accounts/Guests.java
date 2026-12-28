package com.av.pixel.accounts;

import com.av.pixel.credits.Wallet;
import com.av.pixel.credits.Wallet.Balance;
import com.av.pixel.dao.User;
import com.av.pixel.helper.SequenceGeneratorService;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.service.UserTokenService;
import lombok.AllArgsConstructor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/** People who open the 8.0 app without signing in. */
@Service
@AllArgsConstructor
public class Guests {

    static final String NAME = "Guest";

    private final SessionLimit limit;
    private final SequenceGeneratorService sequence;
    private final UserRepository userRepository;
    private final UserTokenService userTokenService;
    private final MeView meView;

    public record Session (String token, Me me) {
    }

    /** @param address from {@link ClientAddress} */
    public Session start (String address) {
        limit.count(address);
        User user = create();
        // Reading the balance makes it: 0 for a guest.
        Me me = meView.of(user.getCode());
        return new Session(userTokenService.registerToken(user.getCode()).getAccessToken(), me);
    }

    /** Whoever can make nothing yet gets less of what costs us money. */
    public static boolean isWithoutCredits (MongoTemplate mongoTemplate, Wallet wallet, String userCode) {
        if (!mongoTemplate.exists(Query.query(Criteria.where("code").is(userCode).and("guest").is(true)), User.class)) {
            return false;
        }
        Balance balance = wallet.balance(userCode);
        return balance.credits() + balance.held() <= 0;
    }

    User create () {
        return userRepository.save(new User().setCode(sequence.getNextUserCode()).setFirstName(NAME).setGuest(true));
    }
}
