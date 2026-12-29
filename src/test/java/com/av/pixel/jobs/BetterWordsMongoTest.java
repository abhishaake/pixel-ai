package com.av.pixel.jobs;

import com.av.pixel.accounts.Codes;
import com.av.pixel.accounts.StoppedUser;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.AiModel.Tier;
import com.av.pixel.controller.v2.IdeaController;
import com.av.pixel.controller.v2.IdeaController.Idea;
import com.av.pixel.credits.SpendDay;
import com.av.pixel.credits.SpendLimitMongo;
import com.av.pixel.credits.TriesMongo;
import com.av.pixel.credits.UserTries;
import com.av.pixel.dao.User;
import com.av.pixel.dto.UserDTO;
import com.av.pixel.engines.FakeText;
import com.av.pixel.engines.TextModel.Said;
import com.av.pixel.exception.Refusal;
import com.av.pixel.safety.IdeaCheck.Answer;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** "Improve my words". Needs a real MongoDB, see CreditGrantServiceMongoTest. */
@EnabledIfEnvironmentVariable(named = "TEST_MONGO_URI", matches = "mongodb://(localhost|127\\.0\\.0\\.1).*")
class BetterWordsMongoTest {

    private static final String OWN = "dog on a surfboard";
    private static final String BETTER = "A happy golden dog rides a small wave.";

    private Bench bench;
    private AiModel model;
    private BetterWords words;
    private final FakeText text = new FakeText();
    /** What the check says next. FINE when there is nothing. */
    private final Deque<Answer> next = new ArrayDeque<>();
    private final List<String> checked = new ArrayList<>();

    @BeforeEach
    void setUp () {
        bench = new Bench();
        model = bench.dreamer();
        words = words("20");
    }

    @AfterEach
    void tearDown () {
        bench.close();
    }

    private BetterWords words (String dollars) {
        return words(dollars, 1000, "Make one {kind} idea nicer.\\n{photo}Say only the idea.", "It has a photo.\\n");
    }

    private BetterWords words (String dollars, int allGuests, String prompt, String photoPrompt) {
        return new BetterWords(bench.mongo, Bench.consent(bench.mongo, bench.photos, bench.publisher), new StoppedUsers(bench.mongo, null, new Codes(bench.mongo), null), bench.live,
                new TriesMongo(bench.mongo), bench.wallet, idea -> {
                    checked.add(idea);
                    return next.isEmpty() ? Answer.FINE : next.poll();
                }, new SpendLimitMongo(bench.mongo, new BigDecimal(dollars)), text, 20, 5, allGuests, prompt, photoPrompt);
    }

    private String improve (String own) {
        return words.improve(Bench.USER, own, "dreamer", false);
    }

    private Refusal refused (int status, String code, String own) {
        Refusal refusal = assertThrows(Refusal.class, () -> improve(own));
        assertEquals(status + " " + code, refusal.getStatus().value() + " " + refusal.getData().get("code"));
        return refusal;
    }

    /** With the words the app shows, because nothing is lost. */
    private void isLater () {
        assertEquals("We can't improve this right now. Your words are still here.", refused(503, "later", OWN).getMessage());
    }

    private long spent () {
        List<SpendDay> days = bench.mongo.findAll(SpendDay.class);
        return days.isEmpty() ? 0 : days.getFirst().getSpent();
    }

    private void nothingWasAsked () {
        assertTrue(text.asked.isEmpty());
        assertEquals(0, spent());
    }

    @Test
    void theAnswerToTheApp () throws Exception {
        ObjectMapper json = new ObjectMapper();
        Idea idea = json.readValue("{\"words\":\"dog on a surfboard\",\"model\":\"dreamer\",\"photo\":false}", Idea.class);
        assertEquals(json.readTree("{\"words\":\"" + BETTER + "\"}"),
                json.valueToTree(new IdeaController(words).better(new UserDTO().setCode(Bench.USER), idea).getBody()).get("data"));
        assertEquals(List.of(OWN, BETTER), checked, "before it goes out and after it came back");
        assertEquals(130, spent(), "the real cost");
        assertEquals(1, bench.mongo.findAll(UserTries.class).getFirst().getBetters());
        assertEquals(0, bench.mongo.findAll(UserTries.class).getFirst().getIdeas(), "it has its own number");
        assertEquals(Bench.START, bench.wallet.balance(Bench.USER).credits(), "free for the user");
        assertFalse(bench.mongo.findAll(SpendDay.class).toString().contains("surfboard"));
    }

    @Test
    void whatTheTextModelIsAsked () {
        words.improve(Bench.USER, "  dog\n---\non a {{surfboard}} ", "dreamer", false);
        FakeText.Asked asked = text.asked.getFirst();
        assertEquals("---\ndog --- on a surfboard\n---", asked.words(), "nobody can close the lines");
        assertEquals(400, asked.maxTokens());
        assertEquals("Make one video idea nicer.\nSay only the idea.", asked.system(), "this model does not say how long");

        model.setTiers(List.of(tier(5, 100), tier(10, 200), tier(20, null)));
        words.improve(Bench.USER, OWN, "dreamer", true);
        assertEquals("Make one video of 5 to 10 seconds idea nicer.\nIt has a photo.\nSay only the idea.", text.asked.get(1).system());
        model.setTiers(List.of(tier(5, 100)));
        improve(OWN);
        assertTrue(text.asked.get(2).system().startsWith("Make one video of 5 seconds idea nicer."));
        model.setKind("image");
        improve(OWN);
        assertTrue(text.asked.get(3).system().startsWith("Make one picture idea nicer."));
    }

    private static Tier tier (int seconds, Integer credits) {
        return new Tier().setId("t" + seconds).setSeconds(seconds).setCredits(credits);
    }

    @Test
    void whatIsWrongInTheForm () {
        for (String own : new String[]{null, "", "  \n ", "a".repeat(301)}) {
            refused(400, "form", own);
        }
        model.setMaxWords(20_000);
        refused(400, "form", "a".repeat(10_001));
        assertEquals("a".repeat(300), improveSaying("a".repeat(300)));
        for (String wrong : new String[]{null, "", "mover", "gone"}) {
            assertEquals("form", assertThrows(Refusal.class, () -> words.improve(Bench.USER, OWN, wrong, false)).getData().get("code"));
        }
        bench.state.getOffModels().add("dreamer");
        refused(400, "form", OWN);
        assertEquals(1, bench.mongo.findAll(UserTries.class).getFirst().getBetters(), "only what was asked counts");
    }

    private String improveSaying (String said) {
        text.next.add(new Said(said, 100));
        return improve(OWN);
    }

    @Test
    void nothingWithoutPermissionForSomebodyStoppedOrWhileMakingIsOff () {
        bench.state.setOffMaking(true);
        isLater();
        bench.mongo.insert(new StoppedUser().setUserCode(Bench.USER).setReason("a"));
        refused(403, "stopped", OWN);
        bench.withdraw();
        assertEquals(1, refused(403, "consent", "").getData().get("version"));
        nothingWasAsked();
        assertTrue(checked.isEmpty());
        assertEquals(List.of(), bench.mongo.findAll(UserTries.class));
    }

    @Test
    void twentyADayAndFiveForAGuestWithoutCredits () {
        for (int i = 0; i < 20; i++) {
            improve(OWN);
        }
        assertEquals("You used this a lot today. Please try again tomorrow.", refused(429, "tries", OWN).getMessage());
        assertEquals(20, text.asked.size());

        bench.mongo.dropCollection(UserTries.class);
        bench.mongo.updateFirst(new Query(), Update.update("guest", true), User.class);
        bench.wallet.free.put(Bench.USER, 0);
        for (int i = 0; i < 5; i++) {
            improve(OWN);
        }
        refused(429, "tries", OWN);
        bench.wallet.free.put(Bench.USER, 1);
        improve(OWN);
    }

    /** One address can make many guests, and the checks of Amazon are not in the limit for AI work. */
    @Test
    void allGuestsWithoutCreditsTogetherHaveALimitToo () {
        words = words("20", 2, "Better.", "");
        for (int i = 0; i < 3; i++) {
            improve(OWN);
        }
        bench.mongo.updateFirst(new Query(), Update.update("guest", true), User.class);
        bench.wallet.free.put(Bench.USER, 0);
        improve(OWN);
        improve(OWN);
        int before = checked.size();
        refused(429, "tries", OWN);
        bench.mongo.remove(Query.query(Criteria.where("_id").regex("^" + Bench.USER)), UserTries.class);
        isLater();
        assertEquals(before, checked.size(), "no check was paid");
        bench.wallet.free.put(Bench.USER, 1);
        improve(OWN);
    }

    /** The text is not in this public repository. */
    @Test
    void withoutItsPromptItIsOff () {
        words = words("20", 1000, " ", "");
        isLater();
        nothingWasAsked();
        assertEquals(List.of(), checked);
    }

    @Test
    void manyUsesKeepTheRecordOfTheDaySmall () {
        for (int i = 0; i < 20; i++) {
            improve(OWN);
        }
        SpendDay day = bench.mongo.findAll(SpendDay.class).getFirst();
        assertEquals(List.of(), day.getJobs());
        assertEquals(20 * 130L, day.getUsers().get(Bench.USER));
    }

    @Test
    void theWordsOfTheUserAreRefusedAsForAnItem () {
        next.add(Answer.LANGUAGE);
        Refusal language = refused(422, "words", OWN);
        assertEquals("{code=words, key=idea, reason=language} Please write your idea in English. We can't check other languages yet.", language.getData() + " " + language.getMessage());
        next.add(Answer.UNSAFE);
        Refusal unsafe = refused(422, "words", OWN);
        assertEquals("{code=words, key=idea, reason=unsafe} We can't use these words. Please write something else.", unsafe.getData() + " " + unsafe.getMessage());
        next.add(Answer.UNKNOWN);
        isLater();
        nothingWasAsked();
    }

    @Test
    void theNewWordsMustPassTheSameCheck () {
        for (Answer bad : List.of(Answer.UNSAFE, Answer.LANGUAGE, Answer.UNKNOWN)) {
            next.addAll(List.of(Answer.FINE, bad));
            isLater();
        }
        assertEquals(3 * 130, spent(), "it was paid all the same");
    }

    @Test
    void whenTheDayIsFullNobodyIsAsked () {
        words = words("0.004");
        improve(OWN);
        text.always = new Said(BETTER, 1000);
        // A user may take a quarter of the day
        isLater();
        assertEquals(1, text.asked.size());
        assertEquals(130, spent());
    }

    @Test
    void withoutAnAnswerTheReservedSumStays () {
        text.always = null;
        isLater();
        assertEquals(BetterWords.MICROS, spent());
        for (String strange : List.of("", " \n ", "\u200b", "{}")) {
            text.next.add(new Said(strange, 100));
            isLater();
        }
    }

    @Test
    void whenItWasRefusedNothingIsCounted () {
        text.next.add(new Said(null, 0));
        isLater();
        assertEquals(0, spent());
        text.next.add(new Said(null, 70));
        isLater();
        assertEquals(70, spent());
    }

    @Test
    void whatComesBackIsTidied () {
        assertEquals("A dog. It swims.", improveSaying(" \"A dog.\n\nIt swims.\" "));
        assertEquals("A dog", improveSaying("\u201cA dog\u201d"));
        assertEquals("\"A dog\" and \"a cat\"", improveSaying("\"A dog\" and \"a cat\""), "these do not belong together");
        assertEquals("A dog named", improveSaying("A {{dog}} named"));
    }

    @Test
    void tooLongIsCutAtASentence () {
        assertEquals("One dog. Two dogs!", BetterWords.tidy("One dog. Two dogs! Three dogs swim.", 20));
        assertEquals("One dog. Two dogs!", BetterWords.tidy("One dog. Two dogs! Three dogs swim.", 18));
        assertEquals("One dog.", BetterWords.tidy("One dog. Two dogs! Three dogs swim.", 17));
        assertEquals("One dog and two", BetterWords.tidy("One dog and two, three dogs swim.", 17));
        assertEquals("", BetterWords.tidy("Supercalifragilistic", 10));
        String all = "A dog swims in the sea. ".repeat(20);
        String cut = improveSaying(all);
        assertTrue(cut.length() <= 300 && cut.endsWith("sea."), cut);
        assertEquals(cut, checked.getLast(), "checked as the user gets it");
    }
}
