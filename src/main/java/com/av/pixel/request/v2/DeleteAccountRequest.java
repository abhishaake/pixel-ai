package com.av.pixel.request.v2;

import lombok.Data;
import lombok.ToString;

@Data
public class DeleteAccountRequest {

    /** Must be true, so that nothing is deleted by accident */
    Boolean confirm;

    /** From Sign in with Apple. Works once, for 5 minutes. */
    @ToString.Exclude
    String appleCode;
}
