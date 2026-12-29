package com.av.pixel.offers;

import com.av.pixel.content.AdminLog;
import com.av.pixel.content.ContentPublisher;
import com.av.pixel.content.Margin;
import com.av.pixel.content.draft.StorePage.Pack;
import com.av.pixel.notices.Edits;
import com.av.pixel.notices.Edits.Problem;
import com.av.pixel.offers.OfferSettings.Pair;
import com.av.pixel.payments.Packs;
import com.av.pixel.request.v2.OfferRequest;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** The switch, the times and the packs of special offers, for the admin page. */
@Component
@Slf4j
public class OfferDesk {

    static final int MOST_PAIRS = 10;
    private static final Pattern PRODUCT = Pattern.compile("[A-Za-z0-9._]{1,100}");
    private static final String TWICE = "This pack is there twice", NOT_LIVE = "This pack is not on the live credits page",
            FOR_EVERYBODY = "This pack is on the credits page for everybody", NO_PRICE = "The US price is missing", NOT_LOWER = "It must be lower than the normal price";

    private final MongoTemplate mongoTemplate;
    private final ContentPublisher content;
    private final Packs packs;
    private final AdminLog adminLog;
    private final Clock clock;

    @Autowired
    public OfferDesk (MongoTemplate mongoTemplate, ContentPublisher content, Packs packs, AdminLog adminLog) {
        this(mongoTemplate, content, packs, adminLog, Clock.systemUTC());
    }

    public OfferDesk (MongoTemplate mongoTemplate, ContentPublisher content, Packs packs, AdminLog adminLog, Clock clock) {
        this.mongoTemplate = mongoTemplate;
        this.content = content;
        this.packs = packs;
        this.adminLog = adminLog;
        this.clock = clock;
    }

    /**
     * @param normalPercent what is left of the normal pack, null when that is not known
     * @param problem       why this pair gives no offer now, or null
     */
    public record Row (String instead, String productId, Integer credits, Integer normalCents, Integer usdCents, Integer normalPercent, Integer percent,
                       String problem) {
    }

    /** @param updated null before the first change. @param waitHours called wait outside, which Java does not allow here */
    public record View (Long updated, boolean on, boolean messages, @JsonProperty("wait") int waitHours, int hours, int days, int lowestPercent, List<Row> pairs) {
    }

    /** Whoever paid for an offer pack gets its credits for ever, so they are written down before anybody can buy it. */
    @EventListener(ApplicationReadyEvent.class)
    public void keepPacks () {
        try {
            for (Pair pair : OfferSettings.now(mongoTemplate).getPairs()) {
                Integer known = packs.credits(pair.productId());
                Integer credits = known == null ? packs.credits(pair.instead()) : known;
                if (credits != null) {
                    Packs.keep(mongoTemplate, pair.productId(), credits, now());
                }
            }
        } catch (RuntimeException e) {
            log.error("[CRITICAL] The offer packs could not be written down: {}", e.getClass().getSimpleName());
        }
    }

    public View view () {
        OfferSettings now = OfferSettings.now(mongoTemplate);
        List<Pack> live = content.livePacks();
        return new View(Edits.millis(now.getUpdated()), now.isOn(), now.isMessages(), now.getWait(), now.getHours(), now.getDays(), Margin.LOWEST_OFFER_PERCENT,
                now.getPairs().stream().map(pair -> row(pair, live)).toList());
    }

    private Row row (Pair pair, List<Pack> live) {
        Pack normal = find(live, pair.instead());
        Integer credits = normal == null ? packs.credits(pair.instead()) : Integer.valueOf(normal.getCredits());
        return new Row(pair.instead(), pair.productId(), credits, normal == null ? null : normal.getUsdCents(), pair.usdCents(),
                normal == null ? null : Margin.ofPack(normal.getCredits(), normal.getUsdCents(), live),
                credits == null || pair.usdCents() == null || live.isEmpty() ? null : Margin.ofPack(credits, pair.usdCents(), live), problem(pair, live));
    }

    /** @return why nobody can get this offer now, or null */
    private String problem (Pair pair, List<Pack> live) {
        Pack normal = find(live, pair.instead());
        if (normal == null) {
            return NOT_LIVE;
        }
        String product = productProblem(pair, normal, live);
        return product != null ? product : pair.usdCents() == null ? NO_PRICE : pair.usdCents() >= normal.getUsdCents() ? NOT_LOWER : null;
    }

    private String productProblem (Pair pair, Pack normal, List<Pack> live) {
        if (find(live, pair.productId()) != null) {
            return FOR_EVERYBODY;
        }
        Integer known = packs.credits(pair.productId());
        return normal == null || known == null || known == normal.getCredits() ? null : givesForEver(known);
    }

    private static String givesForEver (int credits) {
        return "This pack gives " + credits + " credits for ever. It needs a new product id";
    }

    /** @return the credits of both packs, or null when nobody can get this offer now */
    Integer ready (Pair pair) {
        List<Pack> live = content.livePacks();
        if (problem(pair, live) != null) {
            return null;
        }
        int credits = find(live, pair.instead()).getCredits();
        return Packs.keep(mongoTemplate, pair.productId(), credits, now()) == credits ? credits : null;
    }

    boolean isLive (String productId) {
        return find(content.livePacks(), productId) != null;
    }

    /** What is not named stays as it is. Switching off always works. */
    public View save (OfferRequest request) {
        OfferSettings before = OfferSettings.now(mongoTemplate);
        Edits.check(request.getUpdated(), before.getUpdated());
        OfferSettings after = new OfferSettings().setOn(or(request.getOn(), before.isOn())).setMessages(or(request.getMessages(), before.isMessages()))
                .setWait(or(request.getWait(), before.getWait()))
                .setHours(or(request.getHours(), before.getHours())).setDays(or(request.getDays(), before.getDays()))
                .setPairs(request.getPairs() == null ? before.getPairs() : request.getPairs().stream().map(OfferDesk::clean).toList())
                .setUpdated(Edits.next(now(), before.getUpdated()));
        List<Problem> problems = new ArrayList<>();
        range(problems, "wait", after.getWait(), 1, 72, "hours");
        range(problems, "hours", after.getHours(), 24, 168, "hours");
        range(problems, "days", after.getDays(), 30, 365, "days");
        boolean isChecked = request.getPairs() != null || Boolean.TRUE.equals(request.getOn());
        List<Pack> live = isChecked ? content.livePacks() : List.of();
        if (isChecked) {
            check(problems, after, live);
        }
        Edits.check(problems);
        if (isChecked) {
            keep(after.getPairs(), live);
        }
        Edits.replace(mongoTemplate, OfferSettings.ID, after, before.getUpdated());
        adminLog.write("change offer", line(after));
        if (after.getDays() > before.getDays()) {
            Offers.keepFor(mongoTemplate, after.getDays(), now());
        }
        return view();
    }

    private static Pair clean (Pair pair) {
        return pair == null ? new Pair("", "", null) : new Pair(StringUtils.trimToEmpty(pair.instead()), StringUtils.trimToEmpty(pair.productId()), pair.usdCents());
    }

    private static void range (List<Problem> problems, String field, int value, int least, int most, String unit) {
        if (value < least || value > most) {
            problems.add(new Problem(field, "It must be " + least + " to " + most + " " + unit));
        }
    }

    private void check (List<Problem> problems, OfferSettings after, List<Pack> live) {
        List<Pair> pairs = after.getPairs();
        if (after.isOn() && pairs.isEmpty()) {
            problems.add(new Problem("on", "Add a pair first"));
        }
        if (pairs.size() > MOST_PAIRS) {
            problems.add(new Problem("pairs", "There can be at most " + MOST_PAIRS + " pairs"));
            return;
        }
        for (int i = 0; i < pairs.size(); i++) {
            Pair pair = pairs.get(i);
            List<Pair> earlier = pairs.subList(0, i);
            Pack normal = find(live, pair.instead());
            add(problems, i, "instead", normal == null ? NOT_LIVE : earlier.stream().anyMatch(other -> other.instead().equals(pair.instead())) ? TWICE : null);
            add(problems, i, "productId", !PRODUCT.matcher(pair.productId()).matches() ? "It must have 1 to 100 letters, digits, dots or _"
                    : earlier.stream().anyMatch(other -> other.productId().equals(pair.productId())) ? TWICE : productProblem(pair, normal, live));
            add(problems, i, "usdCents", priceProblem(pair, normal, live, after.isOn()));
        }
    }

    private static String priceProblem (Pair pair, Pack normal, List<Pack> live, boolean isNeeded) {
        if (pair.usdCents() == null) {
            return isNeeded ? NO_PRICE : null;
        }
        if (normal == null) {
            return null;
        }
        if (pair.usdCents() >= normal.getUsdCents()) {
            return NOT_LOWER;
        }
        int percent = Margin.ofPack(normal.getCredits(), pair.usdCents(), live);
        return percent >= Margin.LOWEST_OFFER_PERCENT ? null
                : "Only " + Math.max(0, percent) + "% would be left. It must be at least " + Margin.LOWEST_OFFER_PERCENT + "%";
    }

    private static void add (List<Problem> problems, int index, String field, String text) {
        if (text != null) {
            problems.add(new Problem("pairs." + index + "." + field, text));
        }
    }

    /** Before the settings are saved, so nobody can ever be offered a pack whose credits we do not know. */
    private void keep (List<Pair> pairs, List<Pack> live) {
        List<Problem> problems = new ArrayList<>();
        for (int i = 0; i < pairs.size(); i++) {
            int wanted = find(live, pairs.get(i).instead()).getCredits();
            int given = Packs.keep(mongoTemplate, pairs.get(i).productId(), wanted, now());
            add(problems, i, "productId", given == wanted ? null : givesForEver(given));
        }
        Edits.check(problems);
    }

    private static String line (OfferSettings settings) {
        String head = (settings.isOn() ? "on" : "off") + ", wait " + settings.getWait() + " h, " + settings.getHours() + " h, " + settings.getDays() + " days" + (settings.isMessages() ? ", messages by themselves" : "");
        return settings.getPairs().stream().map(pair -> ", " + pair.instead() + " > " + pair.productId()
                + (pair.usdCents() == null ? "" : String.format(Locale.ROOT, " $%d.%02d", pair.usdCents() / 100, pair.usdCents() % 100))).collect(Collectors.joining("", head, ""));
    }

    private static Pack find (List<Pack> packs, String productId) {
        return packs.stream().filter(pack -> Objects.equals(pack.getProductId(), productId)).findFirst().orElse(null);
    }

    private static <T> T or (T wanted, T before) {
        return wanted == null ? before : wanted;
    }

    private Date now () {
        return Date.from(clock.instant());
    }
}
