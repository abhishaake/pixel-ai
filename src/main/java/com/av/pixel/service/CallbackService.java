package com.av.pixel.service;

import com.av.pixel.payments.AdMobCallbackVerifier;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Service
@Slf4j
public class CallbackService {

    private final AdMobCallbackVerifier verifier;
    private final MonetizationService monetizationService;
    private final Set<String> ourAdUnits;
    private final Set<String> rewardPackages;

    public CallbackService (AdMobCallbackVerifier verifier, MonetizationService monetizationService,
                            @Value("${admob.reward.ad-units}") Set<String> ourAdUnits,
                            @Value("${admob.reward.packages}") Set<String> rewardPackages) {
        this.verifier = verifier;
        this.monetizationService = monetizationService;
        this.ourAdUnits = ourAdUnits;
        this.rewardPackages = rewardPackages;
    }

    /** @return the answer for Google. It sends the call again for anything other than 200. */
    public HttpStatus handleAdCallback (String rawQuery) {
        Optional<Map<String, String>> checked;
        try {
            checked = verifier.verify(rawQuery);
        } catch (AdMobCallbackVerifier.KeysUnavailableException e) {
            return HttpStatus.SERVICE_UNAVAILABLE;
        }
        if (checked.isEmpty()) {
            log.warn("Ad callback refused: wrong signature");
            return HttpStatus.FORBIDDEN;
        }

        Map<String, String> values = checked.get();
        String userCode = values.get("user_id");
        String packageId = values.get("custom_data");
        // Google signs calls for every AdMob customer, so the ad must also be ours. The package comes from the
        // phone, so it may only be a reward and never a paid pack. 200, because AdMob's own test call lands here.
        if (!ourAdUnits.contains(values.get("ad_unit")) || packageId == null || !rewardPackages.contains(packageId)
                || StringUtils.isAnyBlank(userCode, values.get("transaction_id"))) {
            log.warn("Ad callback ignored: ad unit {}, package {}", values.get("ad_unit"), packageId);
            return HttpStatus.OK;
        }
        try {
            monetizationService.handleAdPayment(userCode, packageId, values.get("transaction_id"));
            return HttpStatus.OK;
        } catch (Exception e) {
            log.error("Ad reward failed: {}", e.getMessage(), e);
            return HttpStatus.SERVICE_UNAVAILABLE;
        }
    }
}
