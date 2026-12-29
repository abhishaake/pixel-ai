package com.av.pixel.service.impl;

import com.av.pixel.accounts.Identities;
import com.av.pixel.auth.LoginCodeLimiter;
import com.av.pixel.auth.identity.IdentityVerifier;
import com.av.pixel.auth.identity.VerifiedIdentity;
import com.av.pixel.dao.LoginCode;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.dto.UserCreditDTO;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.exception.AuthenticationException;
import com.av.pixel.exception.Error;
import com.av.pixel.helper.SequenceGeneratorService;
import com.av.pixel.helper.UserHelper;
import com.av.pixel.mapper.UserCreditMap;
import com.av.pixel.mapper.UserMap;
import com.av.pixel.repository.LoginCodeRepository;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.request.CodeSignInRequest;
import com.av.pixel.request.SignInRequest;
import com.av.pixel.response.SignInResponse;
import com.av.pixel.response.UserInfoResponse;
import com.av.pixel.service.NotificationService;
import com.av.pixel.service.UserCreditService;
import com.av.pixel.service.UserService;
import com.av.pixel.service.UserTokenService;
import io.micrometer.common.util.StringUtils;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
@Slf4j
@AllArgsConstructor
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;
    private final LoginCodeRepository loginCodeRepository;
    private final UserHelper userHelper;
    private final SequenceGeneratorService sequenceGeneratorService;
    private final UserCreditService userCreditService;
    private final UserTokenService userTokenService;
    private final NotificationService notificationService;
    private final IdentityVerifier identityVerifier;
    private final Identities identities;
    private final LoginCodeLimiter loginCodeLimiter;

    private static final Pattern OLD_APPLE_CODE = Pattern.compile("^[a-z][0-9a-f]{32}\\..+");
    private static final String DEFAULT_NAME = "Creator";

    @Override
    public SignInResponse signIn (SignInRequest signInRequest) {
        if (Objects.isNull(signInRequest)) {
            throw new AuthenticationException();
        }
        String proof = signInRequest.getAuthToken();
        if (StringUtils.isNotEmpty(proof) && OLD_APPLE_CODE.matcher(proof).matches()) {
            // App versions before 8.0 send nothing for Apple that the server can check.
            throw new Error(HttpStatus.FORBIDDEN, "Please update Pixel AI to sign in with Apple");
        }
        VerifiedIdentity identity = identityVerifier.verifyGoogleAccessToken(proof);
        return signIn(identity, UserMap.toUserDTO(signInRequest));
    }

    /** @param profile what the app says about the person. Used only for the name and picture of a new account. */
    private SignInResponse signIn (VerifiedIdentity identity, UserDTO profile) {
        User user = findUser(identity);
        if (Objects.isNull(user)) {
            try {
                user = createAccount(identity, profile);
            } catch (DuplicateKeyException e) {
                // The same person tapped twice and the other request was first.
                user = findUser(identity);
                if (Objects.isNull(user)) {
                    throw e;
                }
            }
        }
        return startSession(user);
    }

    private User findUser (VerifiedIdentity identity) {
        User user = identities.find(identity);
        if (Objects.isNull(user) && identities.isTaken(identity)) {
            log.warn("Sign-in refused: the account with this email is linked to another {} account", identity.provider());
            throw new Error(HttpStatus.FORBIDDEN, "This email belongs to another account. Please contact support");
        }
        return user;
    }

    private User createAccount (VerifiedIdentity identity, UserDTO profile) {
        if (StringUtils.isEmpty(identity.email())) {
            throw new Error(HttpStatus.FORBIDDEN, "Please allow Pixel AI to use your email and try again");
        }
        String firstName = StringUtils.isNotBlank(profile.getFirstName()) ? profile.getFirstName() : identity.name();
        profile.setEmail(identity.email())
                .setFirstName(StringUtils.isNotBlank(firstName) ? firstName : DEFAULT_NAME)
                .setPassword(null);
        userHelper.validateNewUserRequest(profile);
        profile.setPassword(userHelper.getEncodedPassword());
        profile.setCode(sequenceGeneratorService.getNextUserCode());

        // Only Google signs in here. An old app has no proof for Apple
        User user = UserMap.toUserEntity(profile).setGoogleSubject(identity.subject()).setProvider(identity.provider().name())
                .setNoGift(identities.hasLeft(identity) ? true : null);
        identities.stopAgain(identity, user.getCode());
        user = userRepository.save(user);

        UserCredit userCredit = userCreditService.createNewUserCredit(user);
        notificationService.addWelcomeNotification(user.getCode(), userCredit.getAvailable());
        return user;
    }

    private SignInResponse startSession (User user) {
        // Also covers an account whose creation stopped half way.
        UserCredit userCredit = userCreditService.createNewUserCredit(user);
        return UserMap.toResponse(UserMap.toUserDTO(user), UserCreditMap.userCreditDTO(userCredit),
                userTokenService.registerToken(user.getCode()));
    }

    @Override
    public SignInResponse signInWithCode (CodeSignInRequest codeSignInRequest, String caller) {
        if (Objects.isNull(codeSignInRequest) || StringUtils.isEmpty(codeSignInRequest.getCode())) {
            throw new AuthenticationException();
        }
        loginCodeLimiter.startTry(caller, codeSignInRequest.getCode());

        LoginCode loginCode = loginCodeRepository.findByCodeAndDeletedFalse(codeSignInRequest.getCode());
        User user = Objects.isNull(loginCode) ? null : userRepository.findByCodeAndDeletedFalse(loginCode.getUserCode());
        if (Objects.isNull(user)) {
            throw new AuthenticationException();
        }
        loginCodeLimiter.correct(caller);

        int loginCount = Objects.nonNull(loginCode.getSuccessfulLoginCount())
                ? loginCode.getSuccessfulLoginCount() : 0;
        loginCode.setSuccessfulLoginCount(loginCount + 1);
        loginCodeRepository.save(loginCode);

        return startSession(user);
    }

    @Override
    public String logout (String accessToken) {
        userTokenService.expireToken(accessToken);
        // TODO: clear cache
        return "SUCCESS";
    }

    @Override
    public UserInfoResponse getUserInfo (String accessToken) {
        UserDTO userDTO = userTokenService.getUserFromToken(accessToken);
        if (Objects.isNull(userDTO)) {
            throw new AuthenticationException();
        }
        UserCreditDTO userCreditDTO = userCreditService.getUserCredit(userDTO.getCode());

        return new UserInfoResponse()
                .setUser(userDTO)
                .setUserCredit(userCreditDTO);
    }

    @Override
    public Map<String, User> getUserCodeVsUserMap (List<String> userCodes) {
        if (CollectionUtils.isEmpty(userCodes)) {
            return new HashMap<>();
        }
        Set<String> userCodeSet = new HashSet<>(userCodes);

        List<User> users = userRepository.findAllByCodeInAndDeletedFalse(userCodeSet.stream().toList());

        return users.stream().collect(Collectors.toMap(User::getCode, u -> u));
    }
}
