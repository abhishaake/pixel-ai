package com.av.pixel.service.impl;

import com.av.pixel.dao.User;
import com.av.pixel.dao.UserToken;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.dto.UserTokenDTO;
import com.av.pixel.exception.AuthenticationException;
import com.av.pixel.helper.DateUtil;
import com.av.pixel.helper.UserTokenHelper;
import com.av.pixel.mapper.UserMap;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.repository.UserTokenRepository;
import com.av.pixel.service.UserTokenService;
import io.micrometer.common.util.StringUtils;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@Slf4j
@AllArgsConstructor
public class UserTokenServiceImpl implements UserTokenService {

    private static final int BATCH = 1000;

    private final UserTokenRepository userTokenRepository;
    private final UserRepository userRepository;
    private final MongoTemplate mongoTemplate;

    @Override
    public UserTokenDTO registerToken (String userCode) {
        String accessToken = UserTokenHelper.generateToken();
        UserToken userToken = userTokenRepository.save(new UserToken()
                .setTokenHash(UserTokenHelper.hash(accessToken))
                .setUserCode(userCode)
                .setValidity(UserTokenHelper.getDefaultValidity())
                .setExpired(false));
        return new UserTokenDTO()
                .setAccessToken(accessToken)
                .setUserCode(userCode)
                .setValidity(userToken.getValidity())
                .setExpired(false);
    }

    @Override
    public void expireToken (String accessToken) {
        UserToken userToken = findLiveSession(accessToken);
        if (Objects.isNull(userToken)) {
            throw new AuthenticationException();
        }
        userToken.setExpired(true);
        userToken.setAuthToken(null);
        userTokenRepository.save(userToken);
    }

    @Override
    public void endAll (String userCode) {
        mongoTemplate.updateMulti(Query.query(Criteria.where("userCode").is(userCode).and("expired").ne(true)),
                Update.update("expired", true).unset("authToken"), UserToken.class);
    }

    @Override
    public UserDTO getUserFromToken (String accessToken) {
        // TODO : CACHE
        UserToken userToken = findLiveSession(accessToken);
        if (Objects.isNull(userToken)) {
            return null;
        }
        extend(userToken);
        return UserMap.toUserDTO(userRepository.findByCodeAndDeletedFalse(userToken.getUserCode()));
    }

    /** Who uses the app stays signed in. A guest could never come back after the year. Written at most once a day. */
    private void extend (UserToken userToken) {
        long validity = UserTokenHelper.getDefaultValidity();
        if (validity - userToken.getValidity() >= Duration.ofDays(1).toMillis()) {
            mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(userToken.getId())), Update.update("validity", validity), UserToken.class);
        }
    }

    @Override
    public long expireAllTokens (boolean guestsToo) {
        Query living = Query.query(Criteria.where("expired").ne(true));
        living.fields().include("userCode");
        List<UserToken> sessions = mongoTemplate.find(living, UserToken.class);
        long ended = 0;
        for (int from = 0; from < sessions.size(); from += BATCH) {
            List<UserToken> some = sessions.subList(from, Math.min(from + BATCH, sessions.size()));
            // Not Set.of(), which throws when it is asked for null
            Set<String> guests = guestsToo ? Collections.emptySet() : guestsAmong(some);
            List<ObjectId> ids = some.stream().filter(session -> !guests.contains(session.getUserCode())).map(UserToken::getId).toList();
            ended += mongoTemplate.updateMulti(Query.query(Criteria.where("_id").in(ids)),
                    Update.update("expired", true), UserToken.class).getModifiedCount();
        }
        mongoTemplate.updateMulti(Query.query(Criteria.where("authToken").exists(true)),
                new Update().unset("authToken"), UserToken.class);
        log.warn("Signed everyone out{}: {} sessions ended", guestsToo ? "" : " except guests", ended);
        return ended;
    }

    private Set<String> guestsAmong (List<UserToken> sessions) {
        Query guests = Query.query(Criteria.where("code").in(sessions.stream().map(UserToken::getUserCode).toList()).and("guest").is(true));
        return mongoTemplate.find(guests, User.class).stream().map(User::getCode).collect(Collectors.toSet());
    }

    private UserToken findLiveSession (String accessToken) {
        if (StringUtils.isBlank(accessToken)) {
            return null;
        }
        UserToken userToken = userTokenRepository.findFirstByTokenHashAndExpiredFalseAndDeletedFalse(UserTokenHelper.hash(accessToken));
        if (Objects.isNull(userToken)) {
            userToken = userTokenRepository.findByAccessTokenAndExpiredFalseAndDeletedFalse(accessToken);
        }
        if (Objects.isNull(userToken) || Objects.isNull(userToken.getValidity())
                || userToken.getValidity() < DateUtil.currentTimeMillis()) {
            return null;
        }
        return userToken;
    }
}
