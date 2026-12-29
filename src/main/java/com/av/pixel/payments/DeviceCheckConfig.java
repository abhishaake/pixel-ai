package com.av.pixel.payments;

import com.av.pixel.apple.AppleKey;
import com.av.pixel.config.RestTemplateConfig;
import com.av.pixel.content.ContentConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;

/** Chooses who answers for phones. Without the switch and Apple's key nobody gets a free picture. */
@Configuration
@Slf4j
public class DeviceCheckConfig {

    @Bean
    public DeviceCheck deviceCheck (@Qualifier(RestTemplateConfig.QUICK) RestTemplate restTemplate,
                                    @Value("${jobs.free-pictures:false}") boolean isWanted,
                                    @Value("${devicecheck.team:}") String team,
                                    @Value("${devicecheck.key-id:}") String keyId,
                                    @Value("${devicecheck.key:}") String key,
                                    @Value("${devicecheck.test:false}") boolean isTest,
                                    @Value("${devicecheck.stand-in:false}") boolean isStandIn,
                                    @Value("${content.channel:test}") String channel) {
        boolean isLive = ContentConfig.LIVE.equals(channel);
        if (isStandIn && isLive) {
            throw new IllegalStateException("This server cannot be live: devicecheck.stand-in must be false");
        }
        if (isStandIn && isWanted) {
            return new StandInDeviceCheck();
        }
        DeviceCheck apple = new AppleDeviceCheck(restTemplate, new AppleKey(team, keyId, key),
                isTest ? AppleDeviceCheck.TEST : AppleDeviceCheck.LIVE, isWanted);
        if (isWanted && !apple.isOn()) {
            log.error("[CRITICAL] jobs.free-pictures is on, but devicecheck.team, key-id or key is empty. Nobody gets a free picture");
        }
        return apple;
    }
}
