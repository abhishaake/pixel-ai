package com.av.pixel.dao;

import com.av.pixel.dao.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;
import org.springframework.data.mongodb.core.mapping.Document;

@EqualsAndHashCode(callSuper = true)
@Data
@Document(collection = "user_token")
@Accessors(chain = true)
public class UserToken extends BaseEntity {

    String userCode;

    /** Only on sessions made before 8.0. New sessions store {@link #tokenHash} instead. */
    String accessToken;

    /** SHA-256 of the session token, so a copy of this table cannot be used to sign in. */
    String tokenHash;

    String authToken;

    Long validity;

    boolean expired;
}
