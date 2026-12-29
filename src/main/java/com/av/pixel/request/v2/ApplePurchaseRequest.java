package com.av.pixel.request.v2;

import lombok.Data;
import lombok.ToString;

@Data
public class ApplePurchaseRequest {

    /** StoreKit 2's signed transaction (jwsRepresentation). */
    @ToString.Exclude
    String signedTransaction;
}
