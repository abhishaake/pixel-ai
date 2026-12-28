package com.av.pixel.service.impl;

import com.av.pixel.credits.MoneyBench;
import com.av.pixel.dao.Generations;
import com.av.pixel.dao.ImageFlag;
import com.av.pixel.dao.User;
import com.av.pixel.repository.ImageFlagRepository;
import com.av.pixel.request.ImageReportRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class ReportTakedownMongoTest {

    @Test
    void onlyPeopleWhoSignedInCanHideAPost () {
        try (MoneyBench bench = new MoneyBench()) {
            var service = new ReportTakedownServiceImpl(bench.repositories.getRepository(ImageFlagRepository.class), bench.mongo, bench.mail, 3);
            ImageReportRequest request = new ImageReportRequest();
            request.setGenId(bench.mongo.insert(new Generations().setUserCode("P9")).getId().toString());
            for (String guest : new String[]{"G1", "G2", "G3", "G4"}) {
                bench.users.save(new User().setCode(guest).setGuest(true));
                service.report(guest, request);
                service.report(guest, request);
            }
            bench.user("P1", 0);
            bench.user("P2", 0);
            bench.user("P3", 0);
            service.report("P1", request);
            service.report("P2", request);
            assertNull(bench.mongo.findAll(Generations.class).getFirst().getReportHidden());
            assertEquals(6, bench.mongo.findAll(ImageFlag.class).size(), "each is kept, once");

            service.report("P3", request);
            assertEquals(true, bench.mongo.findAll(Generations.class).getFirst().getReportHidden());
        }
    }
}
