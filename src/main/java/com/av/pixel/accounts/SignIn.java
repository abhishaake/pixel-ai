package com.av.pixel.accounts;

import com.av.pixel.auth.identity.IdentityVerifier;
import com.av.pixel.auth.identity.VerifiedIdentity;
import com.av.pixel.dao.User;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.exception.AuthenticationException;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.Refusal;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.request.v2.IdentitySignInRequest;
import com.av.pixel.service.UserCreditService;
import com.av.pixel.service.UserTokenService;
import lombok.AllArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Sign-in of the 8.0 app. What a guest made and bought stays: the guest becomes the account, or joins the one that is there. */
@Service
@AllArgsConstructor
public class SignIn {

    /** The name of somebody who did not tell us one */
    static final String NO_NAME = "Creator";
    private static final int LONGEST_NAME = 60;
    private static final int TRIES = 5;

    private final IdentityVerifier verifier;
    private final Identities identities;
    private final Guests guests;
    private final Join join;
    private final UserRepository userRepository;
    private final MongoTemplate mongoTemplate;
    private final UserCreditService userCredits;
    private final UserTokenService tokens;
    private final MeView meView;
    private final ObjectProvider<MeJob> jobs;

    public record Answer (String token, Me me, boolean joined) {
    }

    /** @param token of the guest, or anything else, which is ignored */
    public Answer signIn (IdentitySignInRequest request, String token) {
        VerifiedIdentity identity = prove(request);
        // Another request can change the guest or the account in between. Then we look again from the start.
        for (int i = 0; i < TRIES; i++) {
            User guest = guest(token);
            User account = identities.find(identity);
            if (guest != null && guest.getJoinedTo() != null && (account == null || !account.getCode().equals(guest.getJoinedTo()))) {
                // An earlier sign-in stopped half way. Only when that is over we know whether the guest is still free
                join.join(guest.getCode(), guest.getJoinedTo());
                guest = guest(token);
            }
            boolean joined = false;
            if (account == null) {
                boolean isFree = guest != null && guest.getJoinedTo() == null;
                account = become(isFree ? guest : guests.create(), identity, request);
            } else if (guest != null) {
                Join.Result result = join.join(guest.getCode(), account.getCode());
                joined = result == Join.Result.JOINED;
                account = result == Join.Result.GONE ? null : account;
            }
            Answer answer = account == null ? null : answer(account.getCode(), joined);
            if (answer != null) {
                return answer;
            }
        }
        throw later();
    }

    private VerifiedIdentity prove (IdentitySignInRequest request) {
        if (request.getProvider() == null) {
            throw new Refusal(HttpStatus.BAD_REQUEST, "form", "Please try again.");
        }
        try {
            return switch (request.getProvider()) {
                case APPLE -> verifier.verifyApple(request.getIdToken(), request.getNonce());
                case GOOGLE -> verifier.verifyGoogle(request.getIdToken(), request.getNonce());
            };
        } catch (Error e) {
            throw e.getHttpStatus() == HttpStatus.SERVICE_UNAVAILABLE ? later()
                    : new Refusal(HttpStatus.FORBIDDEN, "proof", "We could not confirm this sign-in. Please try again.");
        }
    }

    private User guest (String token) {
        UserDTO session = tokens.getUserFromToken(token);
        User user = session == null ? null : userRepository.findByCodeAndDeletedFalse(session.getCode());
        return user != null && Boolean.TRUE.equals(user.getGuest()) ? user : null;
    }

    /** @return null when somebody else was faster: this person has an account now, or this guest is none any more */
    private User become (User guest, VerifiedIdentity identity, IdentitySignInRequest request) {
        // While it is a guest, because everybody else gets first credits when the balance is made
        userCredits.createNewUserCredit(guest.getCode());
        String firstName = name(request.getFirstName());
        if (firstName == null) {
            firstName = StringUtils.defaultIfBlank(name(identity.name()), NO_NAME);
        }
        Update account = Update.update(Identities.field(identity.provider()), identity.subject()).set("provider", identity.provider().name())
                .set("firstName", firstName).unset("guest");
        if (name(request.getLastName()) != null) {
            account.set("lastName", name(request.getLastName()));
        }
        if (identity.email() != null) {
            account.set("email", identity.email());
        }
        // Before it is an account. Otherwise it could make something in between
        identities.stopAgain(identity, guest.getCode());
        Query free = Query.query(Criteria.where("code").is(guest.getCode()).and("guest").is(true).and("joinedTo").is(null).and("deleted").is(false));
        try {
            return mongoTemplate.updateFirst(free, account, User.class).getMatchedCount() == 1 ? guest : null;
        } catch (DuplicateKeyException e) {
            return null;
        }
    }

    private static String name (String text) {
        return StringUtils.trimToNull(StringUtils.left(StringUtils.strip(text), LONGEST_NAME));
    }

    /** @return null when the account was deleted just now */
    private Answer answer (String code, boolean joined) {
        try {
            Me me = meView.of(code);
            MeJob job = jobs.getIfAvailable();
            return new Answer(tokens.registerToken(code).getAccessToken(), job == null ? me : me.with(job.current(code)), joined);
        } catch (AuthenticationException e) {
            return null;
        }
    }

    static Refusal later () {
        return new Refusal(HttpStatus.SERVICE_UNAVAILABLE, "later", "Sign-in is not available right now. Please try again.");
    }
}
