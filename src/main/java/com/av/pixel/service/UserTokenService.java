package com.av.pixel.service;

import com.av.pixel.dto.UserDTO;
import com.av.pixel.dto.UserTokenDTO;

public interface UserTokenService {

    /** Starts a new session. The token is given out once here and is stored only as a hash. */
    UserTokenDTO registerToken(String userCode);

    void expireToken(String accessToken);

    /** Ends every session of this one code. */
    void endAll(String userCode);

    UserDTO getUserFromToken(String accessToken);

    /**
     * Ends the sessions of all users and removes stored Google and Apple tokens. Returns how many ended.
     *
     * @param guestsToo a guest cannot sign in again, so everything this person has would be lost
     */
    long expireAllTokens(boolean guestsToo);
}
