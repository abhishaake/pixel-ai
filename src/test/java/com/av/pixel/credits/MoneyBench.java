package com.av.pixel.credits;

import com.av.pixel.config.SignInIndexes;
import com.av.pixel.dao.Transactions;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.helper.UserCreditHelper;
import com.av.pixel.jobs.Job;
import com.av.pixel.repository.TransactionRepository;
import com.av.pixel.repository.UserCreditRepository;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.service.SesEmailService;
import com.av.pixel.service.impl.TransactionServiceImpl;
import com.av.pixel.service.impl.UserCreditServiceImpl;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Credits on a real MongoDB with a database of its own. */
public class MoneyBench implements AutoCloseable {

    /** First credits of somebody who signs in */
    public static final int FIRST = 5;

    private final MongoClient client;
    public final MongoTemplate mongo;
    public final MongoRepositoryFactory repositories;
    public final UserRepository users;
    public final UserCreditServiceImpl userCredits;
    public final SesEmailService mail = mock(SesEmailService.class);
    public final CreditHistory history;
    public final TestClock clock = new TestClock();
    public final WalletMongo wallet;
    public final V1Payments payments;

    public MoneyBench () {
        client = MongoClients.create(System.getenv("TEST_MONGO_URI"));
        mongo = new MongoTemplate(client, "pixel_unit_" + System.nanoTime());
        repositories = new MongoRepositoryFactory(mongo);
        users = repositories.getRepository(UserRepository.class);
        UserCreditHelper helper = mock(UserCreditHelper.class);
        when(helper.getDefaultUserCredit()).thenReturn(FIRST);
        userCredits = new UserCreditServiceImpl(repositories.getRepository(UserCreditRepository.class), mongo, helper,
                new TransactionServiceImpl(repositories.getRepository(TransactionRepository.class)), mail);
        history = new CreditHistory(mongo);
        wallet = new WalletMongo(mongo, userCredits, history, clock);
        payments = new V1Payments(wallet, history, mail);
        new SignInIndexes(mongo).create();
        new MoneyIndexes(mongo).create();
    }

    /** A user with exactly these credits */
    public String user (String code, int credits) {
        users.save(new User().setCode(code));
        mongo.insert(new UserCredit().setUserCode(code).setAvailable(credits).setUtilised(0));
        return code;
    }

    public Job job (String key, String kind, Job.Stage stage, Job.Outcome outcome) {
        return mongo.save(new Job().setId(key).setKind(kind).setStage(stage).setOutcome(outcome));
    }

    public UserCredit credit (String userCode) {
        return mongo.findAll(UserCredit.class).stream().filter(c -> c.getUserCode().equals(userCode)).findFirst().orElseThrow();
    }

    public List<Transactions> rows () {
        return mongo.findAll(Transactions.class);
    }

    @Override
    public void close () {
        mongo.getDb().drop();
        client.close();
    }

    /** All at the same moment, each on its own thread. */
    public static <T> List<T> atOnce (List<Callable<T>> calls) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService threads = Executors.newFixedThreadPool(calls.size())) {
            List<Future<T>> futures = calls.stream().map(call -> threads.submit(() -> {
                start.await();
                return call.call();
            })).toList();
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }

    public static class TestClock extends Clock {
        private volatile Instant now = Instant.parse("2027-01-10T12:30:00Z");

        public void move (Duration by) {
            now = now.plus(by);
        }

        @Override
        public Instant instant () {
            return now;
        }

        @Override
        public ZoneId getZone () {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone (ZoneId zone) {
            return this;
        }
    }
}
