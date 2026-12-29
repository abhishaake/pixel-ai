package com.av.pixel.content;

import com.av.pixel.content.draft.FormPiece;
import com.av.pixel.content.draft.FormPiece.Option;
import com.av.pixel.content.draft.Section;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The words the app understands: section types, form pieces and links of contract 1. An installed app cannot learn a
 * new word, so nothing here may change its meaning once 8.0 is out. New ones are added next to the old ones.
 */
public final class ContentRules {

    public static final Pattern ID = Pattern.compile("[a-z0-9]+(-[a-z0-9]+){0,7}");
    public static final Set<String> WHO = Set.of("all", "new", "unpaid", "paid");
    public static final Set<String> ANIMATIONS = Set.of("none", "snow", "confetti", "lights", "hearts", "petals", "fireworks");
    public static final Set<String> PAGES = Set.of("credits", "library", "write", "account");
    /** What a step may set by itself. Everything else can change the cost, so it belongs in a tier of the model. */
    public static final Set<String> STEP_SETTINGS = Set.of("aspect_ratio", "negative_prompt", "seed");
    /** The form piece for the user's own video, whose movement is copied */
    public static final String CLIP = "clip";
    /** The types of form pieces, see {@link #checkForm} */
    public static final Set<String> PIECES = Set.of("photo", CLIP, "choice", "styles", "words", "switch", "shape", "quality");
    /** A photo of a person must show one face, or one that is clearly the biggest. */
    public static final String ONE_FACE = "one-face";
    /** Nobody well known may be in a photo of a person or in the result. */
    public static final String NOT_FAMOUS = "not-famous";
    /** The result is refused for more reasons than usual. */
    public static final String STRICT = "strict";
    /** A photo of a pet or a thing must not show a human face. */
    public static final String NO_FACE = "no-face";
    /** What an effect can ask for in its checks. A name that is not here is refused, so nobody relies on something that is not built. */
    public static final Set<String> CHECKS = Set.of(ONE_FACE, NOT_FAMOUS, STRICT, NO_FACE);
    /** Two big letters, as phones say it. Kosovo has no official code, but phones use this one. */
    public static final Set<String> COUNTRIES = Stream.concat(Stream.of(Locale.getISOCountries()), Stream.of("XK")).collect(Collectors.toUnmodifiableSet());
    /** Companies whose way of talking the server knows. Another one needs a server update, but no app release. */
    public static final Set<String> PROVIDERS = Set.of("fal");

    /** In the text of a credits section the phone puts the price of the smallest pack here, in the user's own currency. */
    private static final String PRICE = "{price}";
    private static final Pattern MONEY = Pattern.compile("\\p{Sc}");

    private static final int SHORTEST_CLIP = 4;
    private static final int LONGEST_CLIP = 10;

    private static final Pattern KEY = Pattern.compile("[a-z][a-zA-Z0-9]{0,23}");

    private enum Kind { TEXT, WORD, EFFECT, EFFECTS, GROUP, PICTURE, LINK }

    private record Field (Kind kind, boolean required, int min, int max, Set<String> words) {
    }

    private static final Map<String, Map<String, Field>> SECTIONS = Map.ofEntries(
            Map.entry("hero", fields("items", effects(1, 5))),
            Map.entry("chips", fields()),
            Map.entry("row", fields("title", text(30), "card", word("normal", "tall", "slim", "wide"),
                    "items", effects(2, 12), "seeAll", optional(Kind.GROUP))),
            Map.entry("grid", fields("title", text(30), "items", effects(2, 12), "seeAll", optional(Kind.GROUP))),
            Map.entry("banner", fields("title", text(40), "line", maybeText(80), "picture", needed(Kind.PICTURE),
                    "button", text(20), "link", needed(Kind.LINK))),
            Map.entry("spotlight", fields("effect", needed(Kind.EFFECT), "title", maybeText(40), "line", maybeText(80))),
            Map.entry("compare", fields("effect", needed(Kind.EFFECT), "title", maybeText(40))),
            Map.entry("collection", fields("title", text(40), "line", maybeText(80), "picture", needed(Kind.PICTURE),
                    "items", effects(2, 30))),
            Map.entry("latest", fields("title", text(30))),
            Map.entry("credits", fields("title", text(40), "line", maybeText(80))),
            Map.entry("notice", fields("text", text(140), "tone", word("info", "warning"), "link", optional(Kind.LINK))),
            Map.entry("heading", fields("title", text(40), "line", maybeText(80))));

    public static final Set<String> SECTION_TYPES = SECTIONS.keySet();

    private ContentRules () {
    }

    /** One field of a section, for the admin page. What a kind does not use is left out. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record FieldView (String kind, boolean required, Integer min, Integer max, List<String> words) {
    }

    public record View (Map<String, Map<String, FieldView>> sections, Set<String> pieces, Set<String> checks, Set<String> who, Set<String> animations, Set<String> pages,
                        Set<String> stepSettings, Set<String> countries, int lowestPercent) {
    }

    /** What the admin page needs to draw its editors, so that a new kind of section appears there by itself. */
    public static View view () {
        Map<String, Map<String, FieldView>> sections = new TreeMap<>();
        SECTIONS.forEach((type, fields) -> {
            Map<String, FieldView> shown = new LinkedHashMap<>();
            fields.forEach((name, field) -> shown.put(name, new FieldView(field.kind().name().toLowerCase(Locale.ROOT), field.required(),
                    field.kind() == Kind.EFFECTS ? field.min() : null, field.kind() == Kind.EFFECTS || field.kind() == Kind.TEXT ? field.max() : null,
                    field.kind() == Kind.WORD ? field.words().stream().sorted().toList() : null)));
            sections.put(type, shown);
        });
        return new View(sections, new TreeSet<>(PIECES), new TreeSet<>(CHECKS), new TreeSet<>(WHO), new TreeSet<>(ANIMATIONS), new TreeSet<>(PAGES),
                new TreeSet<>(STEP_SETTINGS), new TreeSet<>(COUNTRIES), Margin.LOWEST_PERCENT);
    }

    public static void checkSection (Section section, Content content, List<String> groups, Problems problems) {
        String where = "Section " + section.getId();
        problems.errorIf(section.getId() == null || !ID.matcher(section.getId()).matches(), where, "the id is not valid");
        Map<String, Field> fields = section.getType() == null ? null : SECTIONS.get(section.getType());
        if (fields == null || section.getV() != 1) {
            problems.error(where, "the app does not know the type " + section.getType() + " version " + section.getV());
            return;
        }
        Map<String, Object> data = section.getData() == null ? Map.of() : section.getData();
        data.keySet().stream().filter(name -> !fields.containsKey(name))
                .forEach(name -> problems.error(where, "a " + section.getType() + " has no field " + name));
        fields.forEach((name, field) -> {
            Object value = data.get(name);
            if (value == null || "".equals(value)) {
                problems.errorIf(field.required(), where, name + " is missing");
            } else {
                checkField(section.getType(), where, name, field, value, content, groups, problems);
            }
        });
    }

    /** Fields of this section type that hold the name of an uploaded picture. */
    public static List<String> pictureFields (String sectionType) {
        return SECTIONS.get(sectionType).entrySet().stream()
                .filter(field -> field.getValue().kind() == Kind.PICTURE).map(Map.Entry::getKey).toList();
    }

    /** The effects that a section shows, also those that a link in it opens. */
    static List<String> effects (Section section) {
        List<String> effects = new ArrayList<>();
        SECTIONS.getOrDefault(String.valueOf(section.getType()), Map.of()).forEach((name, field) -> {
            Object value = section.getData() == null ? null : section.getData().get(name);
            switch (field.kind()) {
                case EFFECT -> effects.add(String.valueOf(value));
                case EFFECTS -> {
                    if (value instanceof List<?> items) {
                        items.forEach(item -> effects.add(String.valueOf(item)));
                    }
                }
                case LINK -> effects.add(StringUtils.substringAfter(String.valueOf(value), "effect:"));
                default -> {
                }
            }
        });
        return effects;
    }

    /** Apple charges in the currency of the user's country, so an amount written by us would be wrong for many. */
    public static void noMoney (String where, String text, Problems problems) {
        problems.errorIf(text != null && MONEY.matcher(text).find(), where, "it names an amount of money, which differs from country to country");
    }

    private static void checkField (String type, String where, String name, Field field, Object value, Content content,
                                    List<String> groups, Problems problems) {
        switch (field.kind()) {
            case TEXT -> {
                problems.errorIf(!(value instanceof String text) || text.isBlank() || text.length() > field.max(),
                        where, name + " must be text of at most " + field.max() + " characters");
                noMoney(where, String.valueOf(value), problems);
                problems.errorIf(String.valueOf(value).contains(PRICE) && !"credits".equals(type), where, "only a credits section may use " + PRICE);
            }
            case WORD -> problems.errorIf(!(value instanceof String word) || !field.words().contains(word), where,
                    name + " must be one of " + field.words());
            case EFFECT -> problems.errorIf(!content.hasReadyEffect(value), where, "there is no ready effect " + value);
            case GROUP -> problems.errorIf(!groups.contains(value), where, "there is no group " + value);
            case PICTURE -> problems.errorIf(!content.hasPublicPicture(value), where, "there is no picture " + value);
            case LINK -> problems.errorIf(!(value instanceof String link) || !isLink(link, content, groups), where,
                    "the link " + value + " does not lead anywhere");
            case EFFECTS -> {
                if (!(value instanceof List<?> items)) {
                    problems.error(where, name + " must be a list");
                    return;
                }
                items.stream().filter(item -> !content.hasReadyEffect(item))
                        .forEach(item -> problems.error(where, "there is no ready effect " + item));
                problems.errorIf(new HashSet<>(items).size() != items.size(), where, "an effect is in the list twice");
                problems.errorIf(items.size() < field.min() || items.size() > field.max(), where,
                        name + " needs " + field.min() + " to " + field.max() + " effects");
            }
        }
    }

    /** A step names either a file of ours, always with a folder, or a clip that the user adds. */
    public static boolean isFormClip (String clip) {
        return clip != null && !clip.contains("/");
    }

    private static boolean isLink (String link, Content content, List<String> groups) {
        String[] parts = link.split(":", 2);
        return parts.length == 2 && switch (parts[0]) {
            case "effect" -> content.hasReadyEffect(parts[1]);
            case "group" -> groups.contains(parts[1]);
            case "model" -> content.models().containsKey(parts[1]) && content.models().get(parts[1]).isShown();
            case "page" -> PAGES.contains(parts[1]);
            default -> false;
        };
    }

    /** How many effects such a section must have, or 0 */
    static int fewestEffects (String sectionType) {
        return SECTIONS.getOrDefault(String.valueOf(sectionType), Map.of()).values().stream().filter(field -> field.kind() == Kind.EFFECTS).mapToInt(Field::min).max().orElse(0);
    }

    public static void checkForm (String where, List<FormPiece> form, Content content, Problems problems) {
        Set<String> keys = new HashSet<>();
        for (FormPiece piece : form) {
            String name = where + ", form piece " + piece.getKey();
            problems.errorIf(piece.getKey() == null || !KEY.matcher(piece.getKey()).matches() || piece.getKey().startsWith("step"),
                    name, "the key is not valid");
            problems.errorIf(!keys.add(piece.getKey()), name, "the key is used twice");
            problems.errorIf(piece.getLabel() == null || piece.getLabel().isBlank() || piece.getLabel().length() > 40, name,
                    "the label must have 1 to 40 characters");
            problems.errorIf(piece.getV() != 1, name, "the app does not know version " + piece.getV());
            switch (String.valueOf(piece.getType())) {
                case "photo" -> {
                    problems.errorIf(!Set.of("person", "pet", "any").contains(String.valueOf(piece.getSubject())), name,
                            "subject must be person, pet or any");
                    problems.errorIf("person".equals(piece.getSubject()) && !isFrame(piece.getFrame()), name, "frame must be face, waist or full");
                    problems.errorIf(piece.getOptions() != null, name, "a photo has no options");
                    problems.errorIf(Boolean.TRUE.equals(piece.getOptional()), name, "a photo cannot be optional, because the recipe needs it");
                }
                case CLIP -> {
                    problems.errorIf(piece.getMax() == null || piece.getMax() < SHORTEST_CLIP || piece.getMax() > LONGEST_CLIP, name,
                            "max must be " + SHORTEST_CLIP + " to " + LONGEST_CLIP + " seconds");
                    problems.errorIf(!"person".equals(piece.getSubject()), name, "subject must be person");
                    problems.errorIf(!isFrame(piece.getFrame()), name, "frame must be face, waist or full");
                    problems.errorIf(piece.getOptions() != null, name, "a clip has no options");
                    problems.errorIf(Boolean.TRUE.equals(piece.getOptional()), name, "a clip cannot be optional, because the recipe needs it");
                }
                case "words" -> problems.errorIf(piece.getMax() == null || piece.getMax() < 1 || piece.getMax() > 500, name,
                        "max must be 1 to 500 characters");
                case "switch" -> {
                    problems.errorIf(piece.getOptions() != null, name, "a switch has no options");
                    problems.errorIf(Boolean.TRUE.equals(piece.getOptional()), name, "optional can only be false for a switch, and then it must be on");
                }
                case "choice", "styles", "shape", "quality" -> checkOptions(name, piece, content, problems);
                default -> problems.error(name, "the app does not know the type " + piece.getType());
            }
        }
        problems.errorIf(form.stream().filter(piece -> CLIP.equals(piece.getType())).count() > 1, where, "only one clip is possible");
        problems.errorIf(form.stream().filter(ContentRules::hasPrices).count() > 1, where, "only one form piece may change the price");
    }

    private static boolean isFrame (String frame) {
        return Set.of("face", "waist", "full").contains(String.valueOf(frame));
    }

    /** A switch that must be on, or nothing begins */
    public static boolean isMust (FormPiece piece) {
        return "switch".equals(piece.getType()) && Boolean.FALSE.equals(piece.getOptional());
    }

    public static boolean hasPrices (FormPiece piece) {
        return piece.getOptions() != null && piece.getOptions().stream().anyMatch(option -> option.getCredits() != null);
    }

    private static void checkOptions (String name, FormPiece piece, Content content, Problems problems) {
        List<Option> options = piece.getOptions() == null ? List.of() : piece.getOptions();
        problems.errorIf(options.size() < 2 || options.size() > 12, name, "it needs 2 to 12 options");
        problems.errorIf(options.stream().map(Option::getId).distinct().count() != options.size(), name, "two options have the same id");
        for (Option option : options) {
            problems.errorIf(option.getId() == null || !ID.matcher(option.getId()).matches(), name, "an option id is not valid");
            problems.errorIf(option.getLabel() == null || option.getLabel().isBlank() || option.getLabel().length() > 24, name,
                    "option labels must have 1 to 24 characters");
            problems.errorIf(("styles".equals(piece.getType()) || option.getPicture() != null) && !content.hasPublicPicture(option.getPicture()), name,
                    "option " + option.getId() + " has no picture that phones can open");
        }
        problems.errorIf(hasPrices(piece) && options.stream().anyMatch(option -> option.getCredits() == null), name,
                "either every option has a price or none");
    }

    private static Map<String, Field> fields (Object... namesAndFields) {
        Map<String, Field> fields = new LinkedHashMap<>();
        for (int i = 0; i < namesAndFields.length; i += 2) {
            fields.put((String) namesAndFields[i], (Field) namesAndFields[i + 1]);
        }
        return fields;
    }

    private static Field text (int max) {
        return new Field(Kind.TEXT, true, 1, max, Set.of());
    }

    private static Field maybeText (int max) {
        return new Field(Kind.TEXT, false, 1, max, Set.of());
    }

    private static Field word (String... words) {
        return new Field(Kind.WORD, true, 0, 0, Set.of(words));
    }

    private static Field effects (int min, int max) {
        return new Field(Kind.EFFECTS, true, min, max, Set.of());
    }

    private static Field needed (Kind kind) {
        return new Field(kind, true, 0, 0, Set.of());
    }

    private static Field optional (Kind kind) {
        return new Field(kind, false, 0, 0, Set.of());
    }
}
