package com.av.pixel.accounts;

import com.av.pixel.exception.Refusal;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;

/** Stops a program from making endless guests. Counted in the database, so all servers count together. */
@Component
@Slf4j
public class SessionLimit {

    private final HourCounts counts;
    private final int perIpv4;
    /** For /64, /56 and /48. One person can own any of them. */
    private final List<Integer> perIpv6;
    private final int total;

    @Autowired
    public SessionLimit (MongoTemplate mongoTemplate, @Value("${sessions.per-ipv4-hour:100}") int perIpv4,
                         @Value("${sessions.per-ipv6-64-hour:20}") int per64, @Value("${sessions.per-ipv6-56-hour:60}") int per56,
                         @Value("${sessions.per-ipv6-48-hour:200}") int per48, @Value("${sessions.per-hour:2000}") int total) {
        this(mongoTemplate, perIpv4, List.of(per64, per56, per48), total, Clock.systemUTC());
    }

    SessionLimit (MongoTemplate mongoTemplate, int perIpv4, List<Integer> perIpv6, int total, Clock clock) {
        this.counts = new HourCounts(mongoTemplate, clock);
        this.perIpv4 = perIpv4;
        this.perIpv6 = perIpv6;
        this.total = total;
    }

    /** Counts one more guest, or throws a refusal. The total refuses nobody: one person could fill it for the whole world. */
    public void count (String address) {
        List<String> networks = ClientAddress.networks(address);
        // The smallest first: somebody who is refused must not use up the places of the neighbours.
        for (int i = 0; i < networks.size(); i++) {
            int limit = networks.size() == 1 ? perIpv4 : perIpv6.get(i);
            if (counts.add("", networks.get(i)) > limit) {
                throw new Refusal(HttpStatus.TOO_MANY_REQUESTS, "tries", "Too many new starts from here. Please try again in an hour.");
            }
        }
        if (counts.addToAll() == total + 1) {
            log.error("[CRITICAL] More than {} new guests in one hour", total);
        }
    }
}
