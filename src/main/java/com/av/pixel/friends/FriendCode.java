package com.av.pixel.friends;

import com.av.pixel.accounts.Leaving;
import lombok.Data;
import lombok.experimental.Accessors;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.util.ArrayList;
import java.util.List;

/** What somebody gives to friends. Everybody who is signed in has one. */
@Data
@Accessors(chain = true)
@Document(collection = Leaving.FRIEND_CODES)
public class FriendCode {

    /** Eight letters */
    @Id
    private String id;
    private String userCode;
    /** Fingerprints of the friends for whom this user got credits, or gets them just now */
    private List<String> paid = new ArrayList<>();
}
