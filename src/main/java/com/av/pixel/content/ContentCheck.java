package com.av.pixel.content;

import com.av.pixel.content.Problems.Problem;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.AiModel.Tier;
import com.av.pixel.content.draft.Campaign;
import com.av.pixel.content.draft.Campaign.Look;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.FormPiece;
import com.av.pixel.content.draft.FormPiece.Option;
import com.av.pixel.content.draft.HomeLayout.Season;
import com.av.pixel.content.draft.HomeLayout.Window;
import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.content.draft.Recipe;
import com.av.pixel.content.draft.Recipe.Step;
import com.av.pixel.content.draft.Recipe.Variant;
import com.av.pixel.content.draft.Section;
import com.av.pixel.content.draft.Section.Show;
import com.av.pixel.content.draft.StorePage.Links;
import com.av.pixel.content.draft.StorePage.Pack;
import org.apache.commons.lang3.StringUtils;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Everything that must be right before phones may get it. */
public final class ContentCheck {

    /** The free picture must stay this cheap, because nobody pays for it. */
    /** More does not fit on the buttons of the app */
    private static final int LONGEST_GROUP = 24;
    private static final long FREE_COST_MICROS = 20_000;

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([^}]*)}}");
    private static final Pattern COLOUR = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final Pattern APP_VERSION = Pattern.compile("\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}");
    private static final int LONGEST_FESTIVAL_DAYS = 60;
    private static final int LONGEST_SEASON_DAYS = 100;

    private final Content content;
    private final boolean live;
    private final LocalDateTime now;
    private final Problems problems = new Problems();
    private final Map<String, Integer> margins = new LinkedHashMap<>();

    private ContentCheck (Content content, boolean live, LocalDateTime now) {
        this.content = content;
        this.live = live;
        this.now = now;
    }

    /** @param margins what is left of each price in percent, at the least profitable pack */
    public record Result (Problems problems, Map<String, Integer> margins) {
    }

    /** @param option id of the form option or tier that has this price, or null */
    public record Price (String option, int credits, long costMicros, int percent) {
    }

    public static Result run (Content content, boolean live, LocalDateTime now) {
        ContentCheck check = new ContentCheck(content, live, now);
        check.storeAndLinks();
        content.models().values().forEach(model -> check.guard("Model " + model.getId(), () -> check.model(model)));
        content.effects().values().stream().filter(Effect::isReady)
                .forEach(effect -> check.guard("Effect " + effect.getId(), () -> check.effect(effect)));
        check.guard("Home", check::home);
        check.campaigns(content.campaigns().values().stream().filter(Campaign::isReady).toList());
        return new Result(check.problems, check.margins);
    }

    /**
     * Checks one record as if it were ready, so that somebody sees what is missing while it is being written.
     *
     * @param part effects, models, campaigns, home or store
     * @param id   of a record that is there, or null for home and store
     */
    static List<Problem> one (String part, String id, Content content, boolean live, LocalDateTime now) {
        ContentCheck check = new ContentCheck(content, live, now);
        switch (part) {
            case "effects" -> check.guard("Effect " + id, () -> check.effect(content.effects().get(id)));
            case "models" -> check.guard("Model " + id, () -> check.model(content.models().get(id)));
            case "campaigns" -> {
                List<Campaign> all = new ArrayList<>(content.campaigns().values().stream()
                        .filter(campaign -> campaign.isReady() && !campaign.getId().equals(id)).toList());
                ContentCheck others = new ContentCheck(content, live, now);
                others.campaigns(all);
                // The last one gets the blame when two of them do not fit together
                all.add(content.campaigns().get(id));
                check.campaigns(all);
                return check.problems.getAll().subList(others.problems.getAll().size(), check.problems.getAll().size());
            }
            case "home" -> check.guard("Home", check::home);
            case "store" -> check.storeAndLinks();
            default -> throw new IllegalArgumentException(part);
        }
        return check.problems.getAll();
    }

    /**
     * What each choice costs us and the user, also while other things in the draft are still wrong.
     *
     * @return empty when a model or price is missing
     */
    static List<Price> prices (Effect effect, Content content) {
        return ifThere(() -> new ContentCheck(content, false, null).pricesOf(effect));
    }

    static List<Price> prices (AiModel model, Content content) {
        ContentCheck check = new ContentCheck(content, false, null);
        return ifThere(() -> model.getTiers().stream().filter(tier -> tier.getCredits() != null)
                .map(tier -> check.price(tier.getId(), tier.getCredits(), tier.getCostMicros(), "video".equals(model.getKind()))).toList());
    }

    private static List<Price> ifThere (Supplier<List<Price>> prices) {
        try {
            return prices.get();
        } catch (NullPointerException | ClassCastException | IndexOutOfBoundsException e) {
            return List.of();
        }
    }

    private void storeAndLinks () {
        guard("Credits page", this::store);
        guard("Links", this::links);
    }

    /** A half-written draft can miss anything. That must become a message and not a crash. */
    private void guard (String where, Runnable check) {
        try {
            check.run();
        } catch (NullPointerException | ClassCastException | IndexOutOfBoundsException e) {
            problems.error(where, "something in it is missing or empty that may not be");
        }
    }

    private void store () {
        if (content.store() == null || content.store().getPacks().isEmpty()) {
            problems.error("Credits page", "there are no packs");
            return;
        }
        List<Pack> packs = content.store().getPacks();
        problems.errorIf(isBlank(content.store().getTitle()), "Credits page", "the title is missing");
        ContentRules.noMoney("Credits page", content.store().getTitle() + content.store().getLine(), problems);
        for (Pack pack : packs) {
            Integer given = content.packCredits().get(pack.getProductId());
            problems.errorIf(given != null && given != pack.getCredits(), "Pack " + pack.getProductId(), "the page promises " + pack.getCredits()
                    + " credits, but the server gives " + given + ". Another number needs a new product id");
        }
        problems.errorIf(packs.stream().map(Pack::getProductId).distinct().count() != packs.size(), "Credits page", "a pack is there twice");
        for (Pack pack : packs) {
            ContentRules.noMoney("Pack " + pack.getProductId(), pack.getBadge() + pack.getLine(), problems);
            problems.errorIf(isBlank(pack.getProductId()) || pack.getCredits() <= 0 || pack.getUsdCents() <= 0,
                    "Pack " + pack.getProductId(), "it needs a product id, credits and a price");
        }
        List<Pack> bySize = packs.stream().sorted(Comparator.comparingInt(Pack::getUsdCents)).toList();
        for (int i = 1; i < bySize.size(); i++) {
            Pack small = bySize.get(i - 1);
            Pack big = bySize.get(i);
            problems.errorIf((long) big.getCredits() * small.getUsdCents() < (long) small.getCredits() * big.getUsdCents(),
                    "Pack " + big.getProductId(), "it is worse value than the smaller " + small.getProductId());
        }
    }

    /** A shop without these pages is refused by Apple, and a wrong address opens nothing. */
    private void links () {
        if (content.store() == null) {
            return;
        }
        Links links = content.store().getLinks() == null ? new Links() : content.store().getLinks();
        link("terms", links.getTerms());
        link("privacy", links.getPrivacy());
        link("help", links.getHelp());
        link("rules", links.getRules());
        link("companies", links.getCompanies());
        if (!isBlank(links.getApp())) {
            link("app", links.getApp());
        }
    }

    private void link (String name, String address) {
        if (isBlank(address)) {
            problem("Links", "the address of the page " + name + " is missing");
        } else {
            problems.errorIf(!isWebPage(address), "Links", "the address of the page " + name + " must begin with https:// and a name");
        }
    }

    private static boolean isWebPage (String address) {
        try {
            URI page = new URI(address);
            return "https".equals(page.getScheme()) && page.getHost() != null && page.getUserInfo() == null;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private void model (AiModel model) {
        String where = "Model " + model.getId();
        problems.errorIf(isBlank(model.getName()), where, "it needs a name");
        problems.errorIf(!ContentRules.PROVIDERS.contains(String.valueOf(model.getProvider())), where, "the server does not know the provider " + model.getProvider());
        problems.errorIf(!isBlank(model.getEndpoint()) && isBlank(model.getPhotoField()), where, "photoField must say how it wants to get a photo");
        problems.errorIf(!Set.of("video", "image").contains(String.valueOf(model.getKind())), where, "kind must be video or image");
        problems.errorIf(model.getTiers().isEmpty(), where, "it has no tiers");
        for (Tier tier : model.getTiers()) {
            problems.errorIf(isBlank(tier.getId()) || tier.getCostMicros() <= 0, where, "each tier needs an id and a cost");
            if (tier.getCredits() != null) {
                margin(where, price(tier.getId(), tier.getCredits(), tier.getCostMicros(), "video".equals(model.getKind())));
            }
        }
        if (model.isShown()) {
            boolean video = "video".equals(model.getKind());
            problems.errorIf(isBlank(model.getLine()) || model.getLine().length() > 60, where, "the line must have 1 to 60 characters");
            problems.errorIf(model.getMaxWords() < 100 || model.getMaxWords() > 4000, where, "maxWords must be 100 to 4000");
            problems.errorIf(model.getShapes().stream().anyMatch(shape -> isBlank(shape.getId()) || isBlank(shape.getLabel()) || shape.getSettings().isEmpty()),
                    where, "each shape needs an id, a label and settings");
            problems.errorIf(!isBlank(model.getTextEndpoint()) && model.getShapes().isEmpty(), where, "a model that works from words needs at least one shape");
            problems.errorIf(model.getTiers().stream().anyMatch(tier -> tier.getCredits() != null && (isBlank(tier.getLabel()) || video && tier.getSeconds() == null)),
                    where, "each tier that is sold needs a label, and a video its length");
            problems.errorIf(model.getTiers().stream().allMatch(tier -> tier.getCredits() == null), where, "it is shown but has no price");
            if (isBlank(model.getEndpoint()) && isBlank(model.getTextEndpoint())) {
                problem(where, "it is shown but not connected yet");
            }
        }
    }

    private void effect (Effect effect) {
        int errorsBefore = problems.getErrors().size();
        String where = "Effect " + effect.getId();
        boolean video = "video".equals(effect.getKind());
        problems.errorIf(isBlank(effect.getTitle()) || effect.getTitle().length() > 28, where, "the title must have 1 to 28 characters");
        problems.errorIf(isBlank(effect.getLine()) || effect.getLine().length() > 60, where, "the line must have 1 to 60 characters");
        problems.errorIf(content.home() == null || !content.home().getGroups().contains(effect.getGroup()), where,
                "there is no group " + effect.getGroup());
        problems.errorIf(!video && !"image".equals(effect.getKind()), where, "kind must be video or image");
        problems.errorIf(video && effect.getSeconds() == null, where, "a video needs its length");
        problems.errorIf(effect.getSound() != null && !Set.of("music", "sound").contains(effect.getSound()), where,
                "sound must be music, sound or empty");
        for (String name : video ? List.of("poster", "large", "loop", "full") : List.of("poster", "large")) {
            MediaAsset asset = content.media().get("fx/" + effect.getId() + "/" + name);
            problems.errorIf(asset == null, where, "the " + name + " file is not uploaded");
            problems.errorIf(asset != null && !asset.getType().equals(Set.of("loop", "full").contains(name) ? MediaProbe.MP4 : MediaProbe.WEBP),
                    where, "the " + name + " file has the wrong type");
        }
        String before = "fx/" + effect.getId() + "/before";
        problems.errorIf(effect.isSameFrame() && !content.media().containsKey(before), where, "it has sameFrame but no picture from before");
        problems.errorIf(content.media().containsKey(before) && !content.hasPublicPicture(before), where, "the before file has the wrong type");
        problems.errorIf(video && effect.isStill(), where, "only a picture can have still");
        season(where, effect);
        ContentRules.checkForm(where, effect.getForm(), content, problems);
        checks(where, effect);
        if (effect.getRecipe() == null || effect.getRecipe().getSteps().isEmpty()) {
            problems.error(where, "it has no recipe");
            return;
        }
        recipe(where, effect, errorsBefore);
        if (!isTested(effect, content)) {
            problem(where, "nobody has approved a real result of this recipe yet");
        }
    }

    private void season (String where, Effect effect) {
        if (effect.getSeason() == null) {
            return;
        }
        Season season = seasonOf(effect);
        if (season == null) {
            problems.error(where, "there is no season " + effect.getSeason());
        } else if (now != null && season.getWindows().stream().allMatch(window -> isOver(window.getTo(), now))) {
            problems.warn(where, "its season " + season.getId() + " is over everywhere, so nobody can see this effect any more");
        }
    }

    private Season seasonOf (Effect effect) {
        return content.home() == null || effect.getSeason() == null ? null : seasons().stream()
                .filter(season -> season != null && effect.getSeason().equals(season.getId())).findFirst().orElse(null);
    }

    private List<Season> seasons () {
        return content.home().getSeasons() == null ? List.of() : content.home().getSeasons();
    }

    private void checks (String where, Effect effect) {
        List<String> checks = effect.getChecks() == null ? List.of() : effect.getChecks();
        checks.stream().filter(check -> !ContentRules.CHECKS.contains(String.valueOf(check)))
                .forEach(check -> problems.error(where, "the server does not know the check " + check));
        if ("video".equals(effect.getKind()) && !checks.contains(ContentRules.NO_FACE)
                && effect.getForm().stream().anyMatch(piece -> "photo".equals(piece.getType()) && "pet".equals(piece.getSubject()))) {
            // Or somebody sends a child as the pet and gets a dancing video
            problem(where, "a video of a pet needs the check " + ContentRules.NO_FACE);
        }
        if (effect.getForm().stream().anyMatch(ContentCheck::isClip)) {
            problems.errorIf(!effect.isAdultsOnly(), where, "an effect with a clip must be for adults only");
            problems.errorIf(effect.getForm().stream().noneMatch(piece -> "photo".equals(piece.getType())), where, "an effect with a clip needs a photo too");
            problems.errorIf(effect.getForm().stream().filter(ContentRules::isMust).count() < 2, where,
                    "an effect with a clip needs two switches that must be on, for the photo and for the clip");
        }
    }

    private static boolean isClip (FormPiece piece) {
        return ContentRules.CLIP.equals(piece.getType());
    }

    private void recipe (String where, Effect effect, int errorsBefore) {
        Recipe recipe = effect.getRecipe();
        problems.errorIf(recipe.getTimeLimitSeconds() < 30 || recipe.getTimeLimitSeconds() > 1800, where, "the time limit must be 30 to 1800 seconds");
        steps(where, effect, recipe.getSteps());
        if (!recipe.getBackup().isEmpty()) {
            steps(where + ", backup", effect, recipe.getBackup());
        }
        problems.errorIf(effect.isFree() == recipe.getFree().isEmpty(), where, "the free picture needs its own recipe, and only then");
        if (!recipe.getFree().isEmpty()) {
            steps(where + ", free", effect, recipe.getFree());
        }
        for (Variant variant : recipe.getVariants()) {
            FormPiece piece = piece(effect, variant.getKey());
            problems.errorIf(piece == null || option(piece, variant.getOption()) == null, where,
                    "a variant asks for " + variant.getKey() + " " + variant.getOption() + ", which is not in the form");
            problems.errorIf(variant.getStep() < 1 || variant.getStep() > recipe.getSteps().size()
                    || tier(recipe.getSteps().get(variant.getStep() - 1).getModel(), variant.getTier()) == null, where,
                    "a variant names a step or tier that does not exist");
        }
        lengths(where, effect);
        music(where, effect);
        if (problems.getErrors().size() == errorsBefore) {
            prices(where, effect);
        }
    }

    /** What the app says about the length of each option must be what the model makes. */
    private void lengths (String where, Effect effect) {
        for (FormPiece piece : effect.getForm()) {
            List<Option> options = piece.getOptions() == null ? List.of() : piece.getOptions();
            String at = where + ", form piece " + piece.getKey();
            if (options.stream().allMatch(option -> option.getSeconds() == null)) {
                if ("video".equals(effect.getKind()) && ContentRules.hasPrices(piece) && !effect.getRecipe().getSteps().isEmpty()) {
                    Set<Integer> made = new HashSet<>();
                    options.forEach(option -> made.addAll(secondsMade(effect.getRecipe(), piece.getKey(), option.getId())));
                    made.remove(null);
                    if (made.size() > 1) {
                        problems.warn(at, "its options make videos of " + String.join(" and ", made.stream().sorted().map(String::valueOf).toList())
                                + " seconds, but the app shows " + effect.getSeconds() + " for all of them");
                    }
                }
                continue;
            }
            if (!"video".equals(effect.getKind()) || !ContentRules.hasPrices(piece)) {
                problems.error(at, "only the options that change the price of a video can have seconds");
                continue;
            }
            if (options.stream().anyMatch(option -> option.getSeconds() == null)) {
                problems.error(at, "either every option has seconds or none");
                continue;
            }
            for (Option option : options) {
                Set<Integer> made = secondsMade(effect.getRecipe(), piece.getKey(), option.getId());
                problems.errorIf(!made.equals(Collections.singleton(option.getSeconds())), at, "option " + option.getId() + " says " + option.getSeconds()
                        + " seconds, but the tier of the last step makes " + (made.contains(null) ? "a length that it does not name"
                        : String.join(" or ", made.stream().sorted().map(String::valueOf).toList())));
            }
            backupLength(where, effect.getRecipe(), options);
            problems.errorIf(!options.getFirst().getSeconds().equals(effect.getSeconds()), at,
                    "the effect says " + effect.getSeconds() + " seconds, but its first option " + options.getFirst().getSeconds());
        }
    }

    /** Choices are only about the normal steps, so the backup always makes the same length. Nobody may pay for 10 seconds and get 5. */
    private void backupLength (String where, Recipe recipe, List<Option> options) {
        if (recipe.getBackup().isEmpty()) {
            return;
        }
        Step last = recipe.getBackup().getLast();
        Tier tier = tier(last.getModel(), last.getTier());
        Integer made = tier == null ? null : tier.getSeconds();
        options.stream().filter(option -> !option.getSeconds().equals(made)).forEach(option -> problems.error(where + ", backup",
                "option " + option.getId() + " says " + option.getSeconds() + " seconds, but the backup makes " + (made == null ? "a length that it does not name" : made)));
    }

    /** The length of the last step with this option, whatever the user picks elsewhere. Holds null when a tier does not say it. */
    private Set<Integer> secondsMade (Recipe recipe, String key, String option) {
        int last = recipe.getSteps().size();
        Step step = recipe.getSteps().getLast();
        List<Variant> variants = recipe.getVariants().stream().filter(variant -> variant.getStep() == last).toList();
        Set<String> tiers = new HashSet<>();
        tiers.add(variants.stream().filter(variant -> key.equals(variant.getKey()) && option.equals(variant.getOption()))
                .map(Variant::getTier).findFirst().orElse(step.getTier()));
        variants.stream().filter(variant -> !key.equals(variant.getKey())).forEach(variant -> tiers.add(variant.getTier()));
        Set<Integer> seconds = new HashSet<>();
        tiers.forEach(name -> {
            Tier tier = tier(step.getModel(), name);
            seconds.add(tier == null ? null : tier.getSeconds());
        });
        return seconds;
    }

    private void music (String where, Effect effect) {
        String name = effect.getRecipe().getMusic();
        if (name == null) {
            problems.errorIf("music".equals(effect.getSound()), where, "it promises music, but nothing adds any");
            return;
        }
        MediaAsset file = content.media().get(name);
        problems.errorIf(file == null || !file.isHidden() || !MediaProbe.MP4.equals(file.getType()), where + ", music", "there is no private music " + name);
        problems.errorIf(!"video".equals(effect.getKind()) || effect.getRecipe().getSteps().getLast().getClip() == null, where + ", music",
                "only a video whose last step copies a clip can have music");
    }

    private void steps (String where, Effect effect, List<Step> steps) {
        Set<String> pictures = new HashSet<>();
        Set<String> photos = new HashSet<>();
        Set<String> used = new HashSet<>();
        effect.getForm().stream().filter(piece -> "photo".equals(piece.getType())).forEach(piece -> photos.add(piece.getKey()));
        pictures.addAll(photos);
        effect.getForm().stream().filter(ContentCheck::isClip).forEach(piece -> photos.add(piece.getKey()));
        for (int i = 0; i < steps.size(); i++) {
            Step step = steps.get(i);
            String at = where + ", step " + (i + 1);
            AiModel model = content.models().get(step.getModel());
            if (model == null || model.tier(step.getTier()) == null) {
                problems.error(at, "there is no ready model " + step.getModel() + " with tier " + step.getTier());
                continue;
            }
            // Other settings can change what the work costs, and only a tier says what that is.
            step.getSettings().keySet().stream().filter(name -> !ContentRules.STEP_SETTINGS.contains(name))
                    .forEach(name -> problems.error(at, "the setting " + name + " belongs in a tier of the model, because it can change the cost"));
            boolean fromWords = step.getImages().isEmpty();
            problems.errorIf(isBlank(fromWords ? model.getTextEndpoint() : model.getEndpoint()), at,
                    model.getName() + (fromWords ? " cannot work without a photo" : " cannot use a photo, or is not connected yet"));
            // A model without such an address, one that copies a movement for example, takes no prompt
            problems.errorIf(isBlank(step.getPrompt()) && !isBlank(model.getTextEndpoint()), at, "the prompt is empty");
            problems.errorIf(step.getImages().size() > model.mostPhotos(), at, model.getName() + " takes at most " + model.mostPhotos() + " photos");
            problems.errorIf(step.getEndImage() != null && model.getEndField() == null, at, model.getName() + " takes no last frame");
            problems.errorIf((step.getClip() == null) != (model.getClipField() == null), at, model.getName()
                    + (model.getClipField() == null ? " takes no clip" : " needs a clip"));
            List<String> asked = new ArrayList<>(step.getImages());
            if (step.getEndImage() != null) {
                asked.add(step.getEndImage());
            }
            asked.stream().filter(name -> !pictures.contains(name))
                    .forEach(name -> problems.error(at, "it uses the picture " + name + ", which does not exist at that point"));
            used.addAll(asked);
            if (ContentRules.isFormClip(step.getClip())) {
                problems.errorIf(effect.getForm().stream().noneMatch(piece -> isClip(piece) && step.getClip().equals(piece.getKey())), at,
                        "there is no clip " + step.getClip() + " in the form");
                // The clip is cut to it, or we would pay for more seconds than the user
                tiers(effect.getRecipe(), steps, i).stream().map(model::tier).filter(tier -> tier != null && tier.getSeconds() == null)
                        .forEach(tier -> problems.error(at, "the tier " + tier.getId() + " needs its seconds, because the user's clip is cut to them"));
                Integer most = piece(effect, step.getClip()) == null ? null : piece(effect, step.getClip()).getMax();
                tiers(effect.getRecipe(), steps, i).stream().map(model::tier).filter(tier -> tier != null && tier.getSeconds() != null && most != null && tier.getSeconds() > most)
                        .forEach(tier -> problems.warn(at, "the tier " + tier.getId() + " makes " + tier.getSeconds() + " seconds, but the clip has at most " + most));
                used.add(step.getClip());
            } else if (step.getClip() != null) {
                MediaAsset clip = content.media().get(step.getClip());
                problems.errorIf(clip == null || !clip.isHidden() || !MediaProbe.MP4.equals(clip.getType()), at, "there is no private clip " + step.getClip());
            }
            placeholders(at, effect, step);
            boolean last = i == steps.size() - 1;
            problems.errorIf(last && !model.getKind().equals(effect.getKind()), at, "the last step does not make a " + effect.getKind());
            if (!last && "image".equals(model.getKind())) {
                pictures.add("step" + (i + 1));
            }
        }
        photos.stream().filter(photo -> !used.contains(photo))
                .forEach(photo -> problems.error(where, "the user is asked for " + photo + ", but it is never used"));
    }

    /** The tier of this step and those that a choice can put in its place. Choices are only about the normal steps. */
    private static Set<String> tiers (Recipe recipe, List<Step> steps, int index) {
        Set<String> tiers = new HashSet<>();
        tiers.add(steps.get(index).getTier());
        if (steps == recipe.getSteps()) {
            recipe.getVariants().stream().filter(variant -> variant.getStep() == index + 1).forEach(variant -> tiers.add(variant.getTier()));
        }
        return tiers;
    }

    private void placeholders (String at, Effect effect, Step step) {
        Matcher matcher = PLACEHOLDER.matcher(step.getPrompt() == null ? "" : step.getPrompt());
        while (matcher.find()) {
            FormPiece piece = piece(effect, matcher.group(1));
            // A model says or writes what stands in quotes, and nobody checks yet what a user lets a photo say
            problems.errorIf(piece != null && "words".equals(piece.getType()) && StringUtils.countMatches(step.getPrompt().substring(0, matcher.start()), '"') % 2 == 1,
                    at, "the words of the user in {{" + matcher.group(1) + "}} may not stand between quotes");
            if (piece == null || "photo".equals(piece.getType()) || isClip(piece)) {
                problems.error(at, "the prompt asks for {{" + matcher.group(1) + "}}, which is not in the form");
                continue;
            }
            Map<String, String> texts = effect.getRecipe().getTexts().getOrDefault(piece.getKey(), Map.of());
            // "Off" may say nothing. Without words for "on" the switch would do nothing
            problems.errorIf("switch".equals(piece.getType()) && isBlank(texts.get("true")), at, "there is no text for " + piece.getKey() + " true");
            if (piece.getOptions() != null) {
                piece.getOptions().stream().filter(option -> isBlank(texts.get(option.getId())))
                        .forEach(option -> problems.error(at, "there is no text for " + piece.getKey() + " " + option.getId()));
            }
        }
    }

    private void prices (String where, Effect effect) {
        boolean video = "video".equals(effect.getKind());
        Recipe recipe = effect.getRecipe();
        List<Price> prices = pricesOf(effect);
        problems.errorIf(prices.stream().noneMatch(price -> price.credits() == effect.getCredits()), where,
                "no option costs the normal price of " + effect.getCredits());
        prices.forEach(price -> margin(where, price));
        if (!recipe.getBackup().isEmpty()) {
            int lowest = prices.stream().mapToInt(Price::credits).min().orElse(0);
            int percent = percent(cost(recipe.getBackup(), List.of(), null, null), video, lowest);
            if (percent < Margin.LOWEST_PERCENT) {
                problems.warn(where + ", backup", "only " + percent + "% is left at " + lowest + " credits when the backup is used");
            }
        }
        problems.errorIf(!recipe.getFree().isEmpty() && cost(recipe.getFree(), List.of(), null, null) > FREE_COST_MICROS, where,
                "the free picture costs more than 2 cents");
    }

    private List<Price> pricesOf (Effect effect) {
        boolean video = "video".equals(effect.getKind());
        Recipe recipe = effect.getRecipe();
        FormPiece priced = effect.getForm().stream().filter(ContentRules::hasPrices).findFirst().orElse(null);
        if (recipe.getSteps().isEmpty()) {
            return List.of();
        }
        if (priced == null) {
            return List.of(price(null, effect.getCredits(), cost(recipe.getSteps(), recipe.getVariants(), null, null), video));
        }
        return priced.getOptions().stream().filter(option -> option.getCredits() != null)
                .map(option -> price(option.getId(), option.getCredits(), cost(recipe.getSteps(), recipe.getVariants(), priced.getKey(), option.getId()), video))
                .toList();
    }

    /** The most it can cost with this option, whatever the user picks elsewhere in the form. */
    private long cost (List<Step> steps, List<Variant> variants, String key, String option) {
        long total = 0;
        for (int i = 0; i < steps.size(); i++) {
            String model = steps.get(i).getModel();
            long normal = tier(model, steps.get(i).getTier()).getCostMicros();
            long decided = -1;
            long highestOther = 0;
            for (Variant variant : variants) {
                if (variant.getStep() != i + 1) {
                    continue;
                }
                long other = tier(model, variant.getTier()).getCostMicros();
                if (variant.getKey().equals(key)) {
                    decided = variant.getOption().equals(option) ? Math.max(decided, other) : decided;
                } else {
                    highestOther = Math.max(highestOther, other);
                }
            }
            total += Math.max(decided >= 0 ? decided : normal, highestOther);
        }
        return total;
    }

    private void home () {
        if (content.home() == null || content.home().getSections().isEmpty()) {
            problems.error("Home", "it is empty");
            return;
        }
        List<String> groups = content.home().getGroups();
        problems.errorIf(new HashSet<>(groups).size() != groups.size() || groups.stream().anyMatch(ContentCheck::isBlank), "Home",
                "a group is empty or there twice");
        for (String group : groups) {
            problems.errorIf(group != null && group.length() > LONGEST_GROUP, "Group " + group, "the name must have at most " + LONGEST_GROUP + " characters");
            problems.errorIf(content.effects().values().stream().noneMatch(effect -> effect.isReady() && group.equals(effect.getGroup())),
                    "Group " + group, "it has no effects");
        }
        List<String> searches = content.home().getSearches();
        problems.errorIf(searches.size() > 8, "Home", "at most 8 suggested searches");
        searches.forEach(search -> problems.errorIf(search == null || search.isBlank() || search.length() > 24 || !finds(search), "Home",
                "the suggested search " + search + " finds nothing or is too long"));
        Set<String> ids = new HashSet<>();
        for (Section section : content.home().getSections()) {
            sectionOnce(section, ids);
            if (section.getShow() != null) {
                show("Section " + section.getId(), section.getShow(), null, null);
            }
        }
        seasons().forEach(this::season);
        problems.errorIf(seasons().stream().map(Season::getId).distinct().count() != seasons().size(), "Home", "two seasons have the same id");
        searches.stream().filter(search -> search != null && !search.isBlank() && finds(search) && !finds(search, effect -> effect.getSeason() == null))
                .forEach(search -> problems.warn("Home", "the suggested search " + search + " finds nothing outside a season"));
        for (String who : List.of("new", "unpaid", "paid")) {
            List<Section> always = content.home().getSections().stream().filter(section -> isAlwaysThere(section, who)).toList();
            problems.errorIf(always.stream().filter(section -> "hero".equals(section.getType())).count() != 1, "Home",
                    "for " + who + " users it needs exactly one hero");
            problems.errorIf(always.stream().filter(section -> Set.of("row", "grid").contains(section.getType())).count() < 3, "Home",
                    "for " + who + " users it needs at least 3 rows, without festivals and on the oldest app");
            List<Section> lasting = always.stream().filter(this::isThereAllYear).toList();
            problems.errorIf(isHome(always) && !isHome(lasting), "Home", "for " + who
                    + " users it needs a hero and at least 3 rows that keep enough effects when no season is on");
        }
    }

    private static boolean isHome (List<Section> sections) {
        return sections.stream().filter(section -> "hero".equals(section.getType())).count() == 1
                && sections.stream().filter(section -> Set.of("row", "grid").contains(section.getType())).count() >= 3;
    }

    /** The app leaves out what is not in season. */
    private boolean isThereAllYear (Section section) {
        return ContentRules.effects(section).stream().map(id -> content.effects().get(id)).filter(effect -> effect != null && effect.getSeason() == null).count()
                >= ContentRules.fewestEffects(section.getType());
    }

    private void season (Season season) {
        String where = "Home, season " + season.getId();
        problems.errorIf(season.getId() == null || !ContentRules.ID.matcher(season.getId()).matches(), where, "the id is not valid");
        problems.errorIf(isBlank(season.getName()), where, "the name is missing");
        problems.errorIf(season.getWindows().isEmpty(), where, "it has no dates");
        List<Window> before = new ArrayList<>();
        for (Window window : season.getWindows()) {
            LocalDateTime from = time(where, "from", window.getFrom());
            LocalDateTime to = time(where, "to", window.getTo());
            countries(where, window.getCountries(), null);
            if (from == null || to == null) {
                continue;
            }
            problems.errorIf(!from.isBefore(to), where, "it ends before it starts");
            problems.errorIf(Duration.between(from, to).toDays() > LONGEST_SEASON_DAYS, where, "it is longer than " + LONGEST_SEASON_DAYS + " days");
            before.stream().filter(other -> isSamePlace(window, other) && from.isBefore(LocalDateTime.parse(other.getTo())) && LocalDateTime.parse(other.getFrom()).isBefore(to))
                    .forEach(other -> problems.error(where, "two of its dates overlap in the same country, from " + other.getFrom() + " and from " + window.getFrom()));
            before.add(window);
        }
    }

    private static boolean isSamePlace (Window one, Window other) {
        return one.getCountries() == null ? other.getCountries() == null
                : other.getCountries() != null && !Collections.disjoint(one.getCountries(), other.getCountries());
    }

    private void countries (String where, List<String> countries, List<String> notIn) {
        problems.errorIf(countries != null && notIn != null, where, "it can have countries or notIn, but not both");
        for (List<String> list : Arrays.asList(countries, notIn)) {
            if (list == null) {
                continue;
            }
            problems.errorIf(list.isEmpty(), where, "the list of countries is empty");
            problems.errorIf(new HashSet<>(list).size() != list.size(), where, "a country is there twice");
            list.stream().filter(country -> !ContentRules.COUNTRIES.contains(String.valueOf(country)))
                    .forEach(country -> problems.error(where, "there is no country " + country + ", it must be two big letters such as GB"));
        }
    }

    private static boolean isAlwaysThere (Section section, String who) {
        Show show = section.getShow();
        return show == null || show.getFrom() == null && show.getTo() == null && show.getMinApp() == null && show.getCountries() == null && show.getNotIn() == null
                && (show.getWho() == null || show.getWho().contains("all") || show.getWho().contains(who));
    }

    private void campaigns (List<Campaign> campaigns) {
        Set<String> ids = new HashSet<>();
        if (content.home() != null && content.home().getSections() != null) {
            content.home().getSections().stream().filter(Objects::nonNull).forEach(section -> ids.add(section.getId()));
        }
        List<Campaign> withLook = new ArrayList<>();
        campaigns.forEach(campaign -> guard("Festival " + campaign.getId(), () -> campaign(campaign, ids, withLook)));
    }

    private void campaign (Campaign campaign, Set<String> ids, List<Campaign> withLook) {
        String where = "Festival " + campaign.getId();
        LocalDateTime from = time(where, "from", campaign.getFrom());
        LocalDateTime to = time(where, "to", campaign.getTo());
        if (from == null || to == null) {
            return;
        }
        if (isOver(campaign, now)) {
            problems.warn(where, "it is over, so it is left out");
            return;
        }
        problems.errorIf(isBlank(campaign.getName()), where, "the name is missing");
        problems.errorIf(!from.isBefore(to), where, "it ends before it starts");
        problems.errorIf(Duration.between(from, to).toDays() > LONGEST_FESTIVAL_DAYS, where, "it is longer than " + LONGEST_FESTIVAL_DAYS + " days");
        countries(where, campaign.getCountries(), campaign.getNotIn());
        problems.errorIf(content.home() == null || content.home().getSections().stream().noneMatch(section -> section.getId().equals(campaign.getAfter())),
                where, "Home has no section " + campaign.getAfter() + " to put it after");
        problems.errorIf(campaign.getSections().isEmpty() && campaign.getLook() == null, where, "it changes nothing");
        for (Section section : campaign.getSections()) {
            sectionOnce(section, ids);
            problems.errorIf("hero".equals(section.getType()) || "chips".equals(section.getType()), where, "it may not add a " + section.getType());
            if (section.getShow() != null) {
                show("Section " + section.getId(), section.getShow(), from, to);
                problems.errorIf(isOutside(section.getShow(), campaign), "Section " + section.getId(), "its countries are outside the festival");
            }
            seasons(section, campaign);
        }
        if (campaign.getLook() != null) {
            look(where, campaign.getLook());
            withLook.stream().filter(other -> canMeet(campaign, other)).filter(other -> from.isBefore(LocalDateTime.parse(other.getTo())) && LocalDateTime.parse(other.getFrom()).isBefore(to))
                    .forEach(other -> problems.error(where, "its look overlaps with " + other.getId()));
            withLook.add(campaign);
        }
    }

    /** Whether a phone can be in the audience of both. An unknown country is in every notIn and in no countries. */
    private static boolean canMeet (Campaign one, Campaign other) {
        if (one.getCountries() == null && other.getCountries() == null) {
            return true;
        }
        if (one.getCountries() != null && other.getCountries() != null) {
            return !Collections.disjoint(one.getCountries(), other.getCountries());
        }
        List<String> only = one.getCountries() == null ? other.getCountries() : one.getCountries();
        List<String> not = one.getCountries() == null ? one.getNotIn() : other.getNotIn();
        return not == null || !not.containsAll(only);
    }

    /** What a section says itself is used instead of what its festival says, so it may only make it smaller. */
    private static boolean isOutside (Show show, Campaign festival) {
        if (show.getCountries() != null) {
            return festival.getCountries() != null && !festival.getCountries().containsAll(show.getCountries())
                    || festival.getNotIn() != null && !Collections.disjoint(festival.getNotIn(), show.getCountries());
        }
        return show.getNotIn() != null && (festival.getCountries() != null || festival.getNotIn() != null && !show.getNotIn().containsAll(festival.getNotIn()));
    }

    /** Or the section has a hole on some days. */
    private void seasons (Section section, Campaign festival) {
        Show show = section.getShow() == null ? new Show() : section.getShow();
        boolean hasOwn = show.getCountries() != null || show.getNotIn() != null;
        List<String> countries = hasOwn ? show.getCountries() : festival.getCountries();
        List<String> notIn = hasOwn ? show.getNotIn() : festival.getNotIn();
        String from = show.getFrom() == null ? festival.getFrom() : show.getFrom();
        String to = show.getTo() == null ? festival.getTo() : show.getTo();
        for (String id : new LinkedHashSet<>(ContentRules.effects(section))) {
            Effect effect = content.effects().get(id);
            Season season = effect == null ? null : seasonOf(effect);
            if (season == null) {
                continue;
            }
            Set<String> places = new HashSet<>();
            if (countries != null) {
                places.addAll(countries);
            } else {
                // Null stands for all that no window names
                places.add(null);
                season.getWindows().stream().map(Window::getCountries).filter(Objects::nonNull).forEach(places::addAll);
                places.removeAll(notIn == null ? List.of() : notIn);
            }
            if (places.stream().anyMatch(place -> !covers(season, place, from, to))) {
                problems.warn("Festival " + festival.getId(), "it shows " + id + " on days or in countries that are outside its season " + season.getId());
            }
        }
    }

    private static boolean covers (Season season, String country, String from, String to) {
        List<Window> own = season.getWindows().stream().filter(window -> window.getCountries() != null && window.getCountries().contains(country)).toList();
        List<Window> windows = own.isEmpty() ? season.getWindows().stream().filter(window -> window.getCountries() == null).toList() : own;
        try {
            LocalDateTime covered = LocalDateTime.parse(from);
            for (Window window : windows.stream().sorted(Comparator.comparing(window -> LocalDateTime.parse(window.getFrom()))).toList()) {
                if (!LocalDateTime.parse(window.getFrom()).isAfter(covered) && LocalDateTime.parse(window.getTo()).isAfter(covered)) {
                    covered = LocalDateTime.parse(window.getTo());
                }
            }
            return !covered.isBefore(LocalDateTime.parse(to));
        } catch (DateTimeParseException | NullPointerException e) {
            // There is an error about it already
            return true;
        }
    }

    private boolean finds (String search) {
        return finds(search, effect -> true);
    }

    private boolean finds (String search, Predicate<Effect> which) {
        return !AppSearch.find(content.effects().values().stream().filter(Effect::isReady).filter(which).toList(), search).isEmpty();
    }

    /** A day later than its end, so that it is over in every time zone. */
    static boolean isOver (Campaign campaign, LocalDateTime nowUtc) {
        return isOver(campaign.getTo(), nowUtc);
    }

    private static boolean isOver (String to, LocalDateTime nowUtc) {
        try {
            return LocalDateTime.parse(to).plusDays(1).isBefore(nowUtc);
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    private void sectionOnce (Section section, Set<String> ids) {
        problems.errorIf(!ids.add(section.getId()), "Section " + section.getId(), "the id is used twice");
        ContentRules.checkSection(section, content, content.home() == null ? List.of() : content.home().getGroups(), problems);
        if ("compare".equals(section.getType()) && section.getData() != null) {
            Effect effect = content.effects().get(String.valueOf(section.getData().get("effect")));
            problems.errorIf(effect != null && !effect.isSameFrame(), "Section " + section.getId(),
                    "before and after of this effect do not show the same scene (sameFrame)");
        }
    }

    private void show (String where, Show show, LocalDateTime earliest, LocalDateTime latest) {
        LocalDateTime from = show.getFrom() == null ? null : time(where, "from", show.getFrom());
        LocalDateTime to = show.getTo() == null ? null : time(where, "to", show.getTo());
        problems.errorIf(from != null && to != null && !from.isBefore(to), where, "it ends before it starts");
        problems.errorIf(from != null && earliest != null && from.isBefore(earliest) || to != null && latest != null && to.isAfter(latest),
                where, "its dates are outside the festival");
        problems.errorIf(show.getWho() != null && (show.getWho().isEmpty() || !ContentRules.WHO.containsAll(show.getWho())), where,
                "who must be one or more of " + ContentRules.WHO);
        countries(where, show.getCountries(), show.getNotIn());
        problems.errorIf(show.getMinApp() != null && !APP_VERSION.matcher(show.getMinApp()).matches(), where, "minApp must look like 8.0.0");
    }

    private void look (String where, Look look) {
        if (!isColour(look.getBackground()) || !isColour(look.getAccent()) || !isColour(look.getSecond())) {
            problems.error(where, "the colours must look like #1a0b2e");
            return;
        }
        double text = contrast("#ffffff", look.getBackground());
        problems.errorIf(text < 7, where, String.format("white text is hard to read on %s (%.1f, needs 7)", look.getBackground(), text));
        for (String colour : List.of(look.getAccent(), look.getSecond())) {
            double contrast = contrast(colour, look.getBackground());
            problems.errorIf(contrast < 3, where, String.format("%s is hard to see on %s (%.1f, needs 3)", colour, look.getBackground(), contrast));
        }
        problems.errorIf(look.getAnimation() == null || !ContentRules.ANIMATIONS.contains(look.getAnimation()), where,
                "animation must be one of " + ContentRules.ANIMATIONS);
        problems.errorIf(look.getHeader() != null && !content.hasPublicPicture(look.getHeader()), where, "there is no picture " + look.getHeader());
    }

    /** Contrast of two colours as defined by WCAG, 1 to 21. */
    static double contrast (String one, String two) {
        double a = brightness(one);
        double b = brightness(two);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    private static double brightness (String colour) {
        double[] weights = {0.2126, 0.7152, 0.0722};
        double sum = 0;
        for (int i = 0; i < 3; i++) {
            double part = Integer.parseInt(colour.substring(1 + 2 * i, 3 + 2 * i), 16) / 255.0;
            sum += weights[i] * (part <= 0.04045 ? part / 12.92 : Math.pow((part + 0.055) / 1.055, 2.4));
        }
        return sum;
    }

    /** @return the fingerprint, or null while there is nothing to test yet */
    static String recipe (Effect effect, Content content) {
        try {
            return effect.getRecipe() == null || effect.getRecipe().getSteps().isEmpty() ? null : fingerprint(effect, content);
        } catch (NullPointerException e) {
            return null;
        }
    }

    /** True when a person approved a result made with exactly these prompts, models, settings and clips. */
    static boolean isTested (Effect effect, Content content) {
        return effect.getTestedRecipe() != null && effect.getTestedRecipe().equals(recipe(effect, content));
    }

    /** Stands for everything that decides how a result looks. Words, prices and costs are left out on purpose. */
    static String fingerprint (Effect effect, Content content) {
        Map<String, Object> parts = new HashMap<>();
        parts.put("recipe", effect.getRecipe());
        if (effect.getChecks() != null && !effect.getChecks().isEmpty()) {
            // Only then, or every approval from before would be lost
            parts.put("checks", effect.getChecks().stream().filter(Objects::nonNull).distinct().sorted().toList());
        }
        Map<String, Set<String>> used = usedTiers(effect.getRecipe());
        for (Step step : allSteps(effect.getRecipe())) {
            AiModel model = content.models().get(step.getModel());
            if (model != null) {
                Map<String, Object> settings = new HashMap<>();
                // Another tier of the same model says nothing about this effect
                model.getTiers().stream().filter(tier -> used.get(step.getModel()).contains(tier.getId()))
                        .forEach(tier -> settings.put(tier.getId(), tier.getSettings()));
                parts.put("model " + step.getModel(), Arrays.asList(model.getProvider(), model.getEndpoint(), model.getTextEndpoint(), model.getKind(),
                        model.getPhotoField(), model.getEndField(), model.getClipField(), model.getResultField(), settings));
            }
            if (ContentRules.isFormClip(step.getClip())) {
                parts.put("clip " + step.getClip(), "form:" + step.getClip());
                if (model != null) {
                    // The clip is cut to them, so they decide how long the result is and what we pay
                    Map<String, Object> seconds = new HashMap<>();
                    model.getTiers().stream().filter(tier -> used.get(step.getModel()).contains(tier.getId())).forEach(tier -> seconds.put(tier.getId(), tier.getSeconds()));
                    parts.put("seconds " + step.getModel(), seconds);
                }
            } else if (step.getClip() != null && content.media().containsKey(step.getClip())) {
                parts.put("clip " + step.getClip(), content.media().get(step.getClip()).getKey());
            }
        }
        String music = effect.getRecipe().getMusic();
        if (music != null && content.media().containsKey(music)) {
            parts.put("music " + music, content.media().get(music).getKey());
        }
        return ContentJson.fingerprint(parts);
    }

    /** For each model the tiers that this recipe can use. A draft can be half-written, so whatever leads nowhere is skipped. */
    private static Map<String, Set<String>> usedTiers (Recipe recipe) {
        Map<String, Set<String>> tiers = new HashMap<>();
        allSteps(recipe).forEach(step -> tiers.computeIfAbsent(step.getModel(), model -> new HashSet<>()).add(step.getTier()));
        for (Variant variant : recipe.getVariants() == null ? List.<Variant>of() : recipe.getVariants()) {
            if (variant != null && variant.getStep() >= 1 && variant.getStep() <= recipe.getSteps().size()) {
                tiers.get(recipe.getSteps().get(variant.getStep() - 1).getModel()).add(variant.getTier());
            }
        }
        return tiers;
    }

    /** Names of the clips and music of ours that it uses. The clip of a user is no file of ours. */
    static Set<String> privateFiles (Recipe recipe) {
        Set<String> files = new LinkedHashSet<>();
        allSteps(recipe).stream().map(Step::getClip).filter(clip -> clip != null && !ContentRules.isFormClip(clip)).forEach(files::add);
        if (recipe.getMusic() != null) {
            files.add(recipe.getMusic());
        }
        return files;
    }

    static List<Step> allSteps (Recipe recipe) {
        List<Step> steps = new ArrayList<>(recipe.getSteps());
        steps.addAll(recipe.getBackup());
        steps.addAll(recipe.getFree());
        return steps;
    }

    private void margin (String where, Price price) {
        String at = price.option() == null ? where : where + ", " + price.option();
        margins.put(at, price.percent());
        problems.errorIf(price.percent() < Margin.LOWEST_PERCENT, at, "only " + price.percent() + "% is left at " + price.credits()
                + " credits, the lowest is " + Margin.LOWEST_PERCENT + "%");
    }

    private Price price (String option, int credits, long costMicros, boolean video) {
        return new Price(option, credits, costMicros, percent(costMicros, video, credits));
    }

    private int percent (long costMicros, boolean video, int credits) {
        return Margin.percent(costMicros, video, credits, content.store() == null ? List.of() : content.store().getPacks());
    }

    /** Stops a live Publish, and is only a warning on the test channel. */
    private void problem (String where, String what) {
        if (live) {
            problems.error(where, what);
        } else {
            problems.warn(where, what);
        }
    }

    private LocalDateTime time (String where, String name, String value) {
        try {
            return LocalDateTime.parse(String.valueOf(value));
        } catch (DateTimeParseException e) {
            problems.error(where, name + " must look like 2027-02-07T00:00");
            return null;
        }
    }

    private Tier tier (String model, String tier) {
        AiModel found = content.models().get(model);
        return found == null ? null : found.tier(tier);
    }

    private static FormPiece piece (Effect effect, String key) {
        return effect.getForm().stream().filter(piece -> piece.getKey() != null && piece.getKey().equals(key)).findFirst().orElse(null);
    }

    private static Option option (FormPiece piece, String id) {
        return piece.getOptions() == null ? null
                : piece.getOptions().stream().filter(option -> option.getId().equals(id)).findFirst().orElse(null);
    }

    private static boolean isColour (String value) {
        return value != null && COLOUR.matcher(value).matches();
    }

    private static boolean isBlank (String value) {
        return value == null || value.isBlank();
    }
}
