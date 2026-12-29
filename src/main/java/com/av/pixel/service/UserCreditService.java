package com.av.pixel.service;

import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.dto.UserCreditDTO;
import com.av.pixel.enums.OrderTypeEnum;

public interface UserCreditService {

    UserCredit createNewUserCredit(User user);

    UserCredit createNewUserCredit(String userCode);

    UserCreditDTO getUserCredit(User user);

    UserCreditDTO getUserCredit(String userCode);

    UserCreditDTO debitUserCredit (String userCode, Integer used, OrderTypeEnum orderType, String source, String orderId);

    /**
     * Adds credits unless this grant was added before. Safe to repeat.
     *
     * @return true when this call added them
     */
    boolean addCreditsOnce (String userCode, int credits, String grantId);
}
