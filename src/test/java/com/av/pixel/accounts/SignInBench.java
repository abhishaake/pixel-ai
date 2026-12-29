package com.av.pixel.accounts;

import com.av.pixel.content.AdminLog;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.jobs.FreePictures;
import com.av.pixel.apple.AppleSignIn;
import com.av.pixel.auth.identity.IdentityVerifier;
import com.av.pixel.auth.identity.VerifiedIdentity;
import com.av.pixel.auth.identity.VerifiedIdentity.Provider;
import com.av.pixel.credits.CreditHistory;
import com.av.pixel.credits.MoneyBench;
import com.av.pixel.credits.WalletMongo;
import com.av.pixel.dao.User;
import com.av.pixel.dao.UserCredit;
import com.av.pixel.files.PrivateFiles;
import com.av.pixel.helper.SequenceGeneratorService;
import com.av.pixel.helper.UserCreditHelper;
import com.av.pixel.jobs.JobStore;
import com.av.pixel.jobs.UserFiles;
import com.av.pixel.library.OldItems;
import com.av.pixel.numbers.Steps;
import com.av.pixel.offers.OfferDesk;
import com.av.pixel.offers.Offers;
import com.av.pixel.payments.Packs;
import com.av.pixel.photos.ClipCheck;
import com.av.pixel.photos.PhotoServiceImpl;
import com.av.pixel.repository.TransactionRepository;
import com.av.pixel.repository.UserCreditRepository;
import com.av.pixel.repository.UserRepository;
import com.av.pixel.repository.UserTokenRepository;
import com.av.pixel.request.v2.IdentitySignInRequest;
import com.av.pixel.safety.ImageReader;
import com.av.pixel.safety.SafetyCheck;
import com.av.pixel.service.impl.TransactionServiceImpl;
import com.av.pixel.service.impl.UserCreditServiceImpl;
import com.av.pixel.service.impl.UserTokenServiceImpl;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

/** Servers that sign people in, on a real MongoDB. Each can stop before any of its steps in the database. */
class SignInBench implements AutoCloseable {

    /** The server stops here. No code of ours can catch it. */
    static class Crash extends java.lang.Error {
        Crash () {
            super("crash", null, false, false);
        }
    }

    /** @return false when it came to its end */
    static boolean stops (Runnable work) {
        try {
            work.run();
            return false;
        } catch (Crash e) {
            return true;
        } catch (RuntimeException e) {
            // Spring wraps what comes out of a repository
            if (e.getCause() instanceof Crash) {
                return true;
            }
            throw e;
        }
    }

    final MoneyBench money = new MoneyBench();
    final MongoTemplate mongo = money.mongo;
    final PrivateFiles files = mock(PrivateFiles.class);
    final OldItems oldItems = mock(OldItems.class);
    final ContentPublisher content = mock(ContentPublisher.class);
    final AppleSignIn apple = mock(AppleSignIn.class);
    /** What Apple and Google confirm: the text of the proof and the person */
    final Map<String, VerifiedIdentity> people = new ConcurrentHashMap<>();
    final DefaultListableBeanFactory otherParts = new DefaultListableBeanFactory();
    final Server server;

    SignInBench () {
        new AccountIndexes(mongo).create();
        when(oldItems.deleteAll(anyString())).thenReturn(true);
        server = new Server(-1);
    }

    class Server {
        /** 0 while the parts are put together, because that is no step of the work */
        private int stopsBefore;
        private int steps;
        private final Runnable instead;
        boolean isStopped;
        final UserRepository users;
        final UserTokenServiceImpl tokens;
        final UserCreditServiceImpl credits;
        final Codes codes;
        final Identities identities;
        final Guests guests;
        final Join join;
        final SignIn signIn;
        final Leaving leaving;
        final MeView meView;
        final Offers offers;

        /** @param stopsBefore this step, counted from 1. Never when below 1 */
        Server (int stopsBefore) {
            this(stopsBefore, null);
        }

        /** @param instead of a stop this happens once before that step, and then the work goes on */
        Server (int stopsBefore, Runnable instead) {
            this.instead = instead;
            MongoTemplate weak = stopsBefore < 1 ? mongo
                    : mock(MongoTemplate.class, withSettings().stubOnly().defaultAnswer(call -> through(call.getMethod(), call.getArguments())));
            MongoRepositoryFactory repositories = new MongoRepositoryFactory(weak);
            users = repositories.getRepository(UserRepository.class);
            tokens = new UserTokenServiceImpl(repositories.getRepository(UserTokenRepository.class), users, weak);
            UserCreditHelper first = mock(UserCreditHelper.class);
            when(first.getDefaultUserCredit()).thenReturn(MoneyBench.FIRST);
            credits = new UserCreditServiceImpl(repositories.getRepository(UserCreditRepository.class), weak, first,
                    new TransactionServiceImpl(repositories.getRepository(TransactionRepository.class)), money.mail);
            WalletMongo wallet = new WalletMongo(weak, credits, new CreditHistory(weak));
            codes = new Codes(weak);
            identities = new Identities(weak, users);
            // No Publish here, so nothing is on the credits page until a test says so
            OfferDesk desk = new OfferDesk(weak, content, new Packs(weak), new AdminLog(weak), money.clock);
            offers = new Offers(weak, codes, desk, new Steps(weak, 600, money.clock), money.clock);
            meView = new MeView(users, weak, wallet, codes, mock(FreePictures.class), offers);
            guests = new Guests(null, new SequenceGeneratorService(weak), users, tokens, meView);
            join = new Join(weak, credits, tokens, money.clock);
            IdentityVerifier verifier = mock(IdentityVerifier.class);
            when(verifier.verifyApple(any(), any())).thenAnswer(call -> people.get(call.<String>getArgument(0)));
            when(verifier.verifyGoogle(any(), any())).thenAnswer(call -> people.get(call.<String>getArgument(0)));
            signIn = new SignIn(verifier, identities, guests, join, users, weak, credits, tokens, meView, otherParts.getBeanProvider(MeJob.class));
            PhotoServiceImpl photos = new PhotoServiceImpl(weak, files, mock(ImageReader.class), mock(ClipCheck.class), mock(SafetyCheck.class), wallet, codes, 1);
            leaving = new Leaving(weak, codes, identities, join, tokens, new UserFiles(new JobStore(weak), files, photos, codes), oldItems, apple, money.clock);
            this.stopsBefore = stopsBefore;
        }

        private Object through (Method method, Object[] args) throws Throwable {
            if (stopsBefore > 0 && ++steps >= stopsBefore && (instead == null || !isStopped)) {
                isStopped = true;
                if (instead != null) {
                    instead.run();
                    return invoke(method, args);
                }
                throw new Crash();
            }
            return invoke(method, args);
        }

        private Object invoke (Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(mongo, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }

        SignIn.Answer signIn (String person, String token) {
            return signIn.signIn(request(person), token);
        }
    }

    IdentitySignInRequest request (String person) {
        return new IdentitySignInRequest().setProvider(people.get(person).provider()).setIdToken(person).setNonce("n").setFirstName("Anna");
    }

    /** Somebody Apple or Google knows. The name is the proof, too. */
    String person (String name, Provider provider, String email) {
        people.put(name, new VerifiedIdentity(provider, "id-" + name, email, null));
        return name;
    }

    /** An account from before, with this many credits */
    String account (String code, String person, int credits) {
        VerifiedIdentity identity = people.get(person);
        User user = new User().setCode(code).setFirstName("Anna").setEmail(identity.email());
        mongo.insert(identity.provider() == Provider.APPLE ? user.setAppleSubject(identity.subject()) : user.setGoogleSubject(identity.subject()));
        mongo.insert(new UserCredit().setUserCode(code).setAvailable(credits).setUtilised(0));
        return code;
    }

    record Guest (String code, String token) {
    }

    Guest guest (int credits) {
        String code = server.guests.create().getCode();
        server.credits.createNewUserCredit(code);
        if (credits > 0) {
            server.credits.addCreditsOnce(code, credits, "gift:" + code);
        }
        return new Guest(code, server.tokens.registerToken(code).getAccessToken());
    }

    /** The code of whom this is about */
    String user (Me me) {
        return mongo.findAll(User.class).stream().map(User::getCode).filter(code -> MeView.storeId(code).equals(me.storeId())).findFirst().orElseThrow();
    }

    User user (String code) {
        return mongo.findAll(User.class).stream().filter(user -> user.getCode().equals(code)).findFirst().orElseThrow();
    }

    int credits (String code) {
        return money.credit(code).getAvailable();
    }

    int allCredits () {
        return mongo.findAll(UserCredit.class).stream().mapToInt(UserCredit::getAvailable).sum();
    }

    boolean isSignedIn (String token) {
        return server.tokens.getUserFromToken(token) != null;
    }

    @Override
    public void close () {
        money.close();
    }
}
