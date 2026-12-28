package com.av.pixel.jobs;

import com.av.pixel.accounts.Consent;
import com.av.pixel.accounts.Guests;
import com.av.pixel.accounts.StoppedUsers;
import com.av.pixel.content.LiveContent;
import com.av.pixel.content.LiveContent.LiveModel;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.AiModel.Tier;
import com.av.pixel.credits.SpendLimit;
import com.av.pixel.credits.SpendLimit.Reserved;
import com.av.pixel.credits.Tries;
import com.av.pixel.credits.Wallet;
import com.av.pixel.engines.TextModel;
import com.av.pixel.engines.TextModel.Said;
import com.av.pixel.exception.Refusal;
import com.av.pixel.safety.IdeaCheck;
import com.av.pixel.safety.IdeaCheck.Answer;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.text.BreakIterator;
import java.util.IntSummaryStatistics;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Makes a short idea better, free for the user. What the user wrote and what comes back are both checked like an own idea. */
@Service
@Slf4j
public class BetterWords {

    /** The most that one use may cost, in millionths of a dollar. Usually it is about a tenth of it. */
    static final long MICROS = 1000;
    static final int MAX_TOKENS = 400;

    /** Stands for everybody together in the record of the tries. */
    private static final String ALL = "*";

    private static final List<String> QUOTES = List.of("\"\"", "\u201c\u201d", "''", "\u2018\u2019");

    private final MongoTemplate mongoTemplate;
    private final Consent consent;
    private final StoppedUsers stopped;
    private final LiveContent content;
    private final Tries tries;
    private final Wallet wallet;
    private final IdeaCheck ideaCheck;
    private final SpendLimit limit;
    private final TextModel textModel;
    private final int perDay;
    private final int perDayWithoutCredits;
    private final int perDayAllWithoutCredits;
    /** What the text model is told. Not in here, because everybody can read this code. */
    private final String prompt;
    private final String photoPrompt;

    /**
     * @param prompt      with {kind} for what is made and {photo} for the place of {@code photoPrompt}. \n stands for a new line
     * @param photoPrompt only when a photo goes along
     */
    public BetterWords (MongoTemplate mongoTemplate, Consent consent, StoppedUsers stopped, LiveContent content, Tries tries, Wallet wallet,
                        IdeaCheck ideaCheck, SpendLimit limit, TextModel textModel, @Value("${ideas.better-per-day:20}") int perDay,
                        @Value("${ideas.better-per-day-guest:5}") int perDayWithoutCredits,
                        @Value("${ideas.better-per-day-all-guests:3000}") int perDayAllWithoutCredits,
                        @Value("${ideas.better-prompt:}") String prompt, @Value("${ideas.better-photo-prompt:}") String photoPrompt) {
        this.mongoTemplate = mongoTemplate;
        this.consent = consent;
        this.stopped = stopped;
        this.content = content;
        this.tries = tries;
        this.wallet = wallet;
        this.ideaCheck = ideaCheck;
        this.limit = limit;
        this.textModel = textModel;
        this.perDay = perDay;
        this.perDayWithoutCredits = perDayWithoutCredits;
        this.perDayAllWithoutCredits = perDayAllWithoutCredits;
        this.prompt = prompt.strip().replace("\\n", "\n");
        this.photoPrompt = photoPrompt.strip().replace("\\n", "\n");
        if (this.prompt.isEmpty()) {
            log.warn("\u201cImprove my words\u201d is off, because ideas.better-prompt is not set");
        }
    }

    /** @param model id of the model that the idea is for. @param hasPhoto a photo of the user goes along with the idea */
    public String improve (String userCode, String words, String model, boolean hasPhoto) {
        consent.require(userCode);
        stopped.require(userCode);
        AiModel wanted = model == null ? null : content.model(model).map(LiveModel::model).orElse(null);
        if (words == null || wanted == null || !Prompt.fits(words, wanted.getMaxWords())) {
            throw JobRules.form();
        }
        String own = Prompt.clean(words);
        if (own.isEmpty() || IdeaCheck.isTooLong(own)) {
            throw JobRules.form();
        }
        if (content.isMakingOff() || prompt.isEmpty()) {
            throw later();
        }
        boolean isGuest = Guests.isWithoutCredits(mongoTemplate, wallet, userCode);
        if (!tries.better(userCode, isGuest ? perDayWithoutCredits : perDay)) {
            throw new Refusal(HttpStatus.TOO_MANY_REQUESTS, "tries", "You used this a lot today. Please try again tomorrow.");
        }
        // The checks cost money too, and somebody can make many guests
        if (isGuest && !tries.better(ALL, perDayAllWithoutCredits)) {
            log.warn("All uses of \u201cImprove my words\u201d for guests without credits are used up for today");
            throw later();
        }
        Answer answer = ideaCheck.look(own);
        if (answer != Answer.FINE) {
            throw answer == Answer.UNKNOWN ? later() : JobRules.idea(answer);
        }
        String better = tidy(ask(userCode, own, wanted, hasPhoto), wanted.getMaxWords());
        if (better.isEmpty() || ideaCheck.look(better) != Answer.FINE) {
            throw later();
        }
        return better;
    }

    private String ask (String userCode, String own, AiModel model, boolean hasPhoto) {
        Reserved room = limit.reserveSmall(userCode, MICROS);
        if (room.full() != null) {
            throw later();
        }
        // Without a line end inside, because Prompt.clean takes them out. So the idea cannot close its own lines
        Said said = textModel.ask(prompt.replace("{kind}", kind(model)).replace("{photo}", hasPhoto ? photoPrompt : ""), "---\n" + own + "\n---", MAX_TOKENS);
        if (said == null) {
            // Nobody knows what it cost, so the reserved sum stays
            throw later();
        }
        limit.correctSmall(room.day(), userCode, MICROS, said.micros());
        if (said.text() == null) {
            throw later();
        }
        return said.text();
    }

    private static String kind (AiModel model) {
        if (!"video".equals(model.getKind())) {
            return "picture";
        }
        // The app does not say which length somebody has chosen
        IntSummaryStatistics seconds = model.getTiers().stream().filter(tier -> tier.getCredits() != null).map(Tier::getSeconds)
                .filter(Objects::nonNull).mapToInt(Integer::intValue).summaryStatistics();
        return seconds.getCount() == 0 ? "video"
                : "video of " + (seconds.getMin() == seconds.getMax() ? "" : seconds.getMin() + " to ") + seconds.getMax() + " seconds";
    }

    static String tidy (String said, int max) {
        String text = withoutQuotes(Prompt.clean(said));
        if (Prompt.fits(text, max)) {
            return text;
        }
        BreakIterator sentences = BreakIterator.getSentenceInstance(Locale.ENGLISH);
        sentences.setText(text);
        String cut = "";
        for (int end = sentences.next(); end != BreakIterator.DONE && end < text.length(); end = sentences.next()) {
            String some = text.substring(0, end).strip();
            if (!Prompt.fits(some, max)) {
                break;
            }
            cut = some;
        }
        for (int end = text.lastIndexOf(' '); cut.isEmpty() && end > 0; end = text.lastIndexOf(' ', end - 1)) {
            String some = StringUtils.stripEnd(text.substring(0, end), " ,;:-");
            cut = Prompt.fits(some, max) ? some : "";
        }
        return cut;
    }

    private static String withoutQuotes (String text) {
        for (String pair : QUOTES) {
            if (text.length() > 2 && text.charAt(0) == pair.charAt(0) && text.charAt(text.length() - 1) == pair.charAt(1)) {
                String inside = text.substring(1, text.length() - 1);
                // "This" and "that": then they do not belong together
                return inside.indexOf(pair.charAt(0)) < 0 && inside.indexOf(pair.charAt(1)) < 0 ? inside.strip() : text;
            }
        }
        return text;
    }

    private static Refusal later () {
        return new Refusal(HttpStatus.SERVICE_UNAVAILABLE, "later", "We can't improve this right now. Your words are still here.");
    }
}
