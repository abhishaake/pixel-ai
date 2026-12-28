package com.av.pixel.accounts;

import com.av.pixel.dao.User;
import com.av.pixel.exception.Error;
import com.av.pixel.repository.UserRepository;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.Date;

/** What the admin page shows of a user before it gives credits. No name, no email and nothing they made. */
@Component
@AllArgsConstructor
public class People {

    private final UserRepository userRepository;
    private final MeView meView;
    private final Codes codes;
    private final StoppedUsers stopped;

    /**
     * @param who     new, unpaid or paid
     * @param stopped null when this person may make new things
     */
    public record Person (String code, boolean guest, int credits, int held, String who, Date since, Stopped stopped) {
    }

    public record Stopped (String reason, Date at) {
    }

    /** @param userCode also that of a guest who signed in since. Then the account answers, because its credits are there */
    public Person find (String userCode) {
        User user = userRepository.findByCodeAndDeletedFalse(codes.of(userCode).getFirst());
        if (user == null) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no such user");
        }
        Me me = meView.of(user.getCode());
        StoppedUser stop = stopped.find(user.getCode());
        return new Person(user.getCode(), me.guest(), me.credits(), me.held(), me.who(), user.getCreated(),
                stop == null ? null : new Stopped(stop.getReason(), stop.getAt()));
    }
}
