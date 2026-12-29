package com.av.pixel.request.v2;

import com.av.pixel.auth.identity.VerifiedIdentity;
import lombok.Data;
import lombok.ToString;
import lombok.experimental.Accessors;

@Data
@Accessors(chain = true)
public class IdentitySignInRequest {

    VerifiedIdentity.Provider provider;

    @ToString.Exclude
    String idToken;

    /** The random text the app made for this sign-in. */
    @ToString.Exclude
    String nonce;

    String firstName;

    String lastName;
}
