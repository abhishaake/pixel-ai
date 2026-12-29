package com.av.pixel.accounts;

import com.av.pixel.auth.identity.VerifiedIdentity.Provider;
import com.av.pixel.dao.User;
import com.av.pixel.exception.AuthenticationException;
import com.av.pixel.repository.UserRepository;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.util.Set;

/** What the Account page shows about the person. */
@Component
@AllArgsConstructor
public class AccountView {

    private final UserRepository userRepository;

    /** @param email only its first letter and what is behind the @ */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Account (String name, String email, Provider provider, boolean guest) {
    }

    public Account of (String userCode) {
        User user = userRepository.findByCodeAndDeletedFalse(userCode);
        if (user == null) {
            throw new AuthenticationException();
        }
        boolean hasName = StringUtils.isNotBlank(user.getFirstName()) && !Set.of(Guests.NAME, SignIn.NO_NAME).contains(user.getFirstName());
        String name = hasName ? StringUtils.strip(user.getFirstName() + " " + StringUtils.defaultString(user.getLastName())) : null;
        return new Account(name, hidden(user.getEmail()), provider(user), Boolean.TRUE.equals(user.getGuest()));
    }

    static String hidden (String email) {
        int at = email == null ? -1 : email.lastIndexOf('@');
        return at < 1 ? null : email.substring(0, email.offsetByCodePoints(0, 1)) + "•••" + email.substring(at);
    }

    /** People from before 8.0 have no provider written down, only its id for them. */
    private static Provider provider (User user) {
        if (user.getProvider() != null) {
            return Provider.valueOf(user.getProvider());
        }
        if (Identities.subject(user, Provider.APPLE) != null) {
            return Provider.APPLE;
        }
        return Identities.subject(user, Provider.GOOGLE) != null ? Provider.GOOGLE : null;
    }
}
