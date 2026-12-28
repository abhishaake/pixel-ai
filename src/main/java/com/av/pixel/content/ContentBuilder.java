package com.av.pixel.content;

import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.AiModel.Tier;
import com.av.pixel.content.draft.Campaign;
import com.av.pixel.content.draft.Campaign.Look;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.FormPiece;
import com.av.pixel.content.draft.FormPiece.Option;
import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.content.draft.Section;
import com.av.pixel.content.draft.Section.Show;
import com.av.pixel.content.draft.StorePage.Ads;
import com.av.pixel.content.draft.StorePage.Links;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.commons.lang3.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns checked drafts into the files phones read. Every public field is named here on purpose: a new field in a draft
 * stays private until somebody adds it to this class. Prompts, suppliers and costs must never appear here.
 */
public final class ContentBuilder {

    public static final String HOME = "home";
    public static final String CATALOG = "catalog";
    public static final String STORE = "store";

    private static final String LOCALE = "en";

    private final Content content;

    private ContentBuilder (Content content) {
        this.content = content;
    }

    /** @return the JSON of each file by name */
    public static Map<String, String> build (Content content, LocalDateTime now) {
        ContentBuilder builder = new ContentBuilder(content);
        Map<String, String> files = new LinkedHashMap<>();
        files.put(HOME, ContentJson.write(builder.home(now)));
        files.put(CATALOG, ContentJson.write(builder.catalog()));
        files.put(STORE, ContentJson.write(builder.store()));
        return files;
    }

    /** What phones would get of this effect. Its poster must be there. */
    static JsonNode effect (Effect effect, Content content) {
        return ContentJson.read(ContentJson.write(new ContentBuilder(content).effect(effect)));
    }

    private Map<String, Object> home (LocalDateTime now) {
        List<Campaign> festivals = content.campaigns().values().stream()
                .filter(campaign -> campaign.isReady() && !ContentCheck.isOver(campaign, now))
                .sorted(Comparator.comparing(Campaign::getFrom).thenComparing(Campaign::getId)).toList();
        List<Object> sections = new ArrayList<>();
        for (Section section : content.home().getSections()) {
            sections.add(section(section, null));
            festivals.stream().filter(festival -> section.getId().equals(festival.getAfter()))
                    .forEach(festival -> festival.getSections().forEach(extra -> sections.add(section(extra, festival))));
        }
        List<Object> looks = festivals.stream().filter(festival -> festival.getLook() != null).map(this::look).toList();
        return object("contract", ContentConfig.CONTRACT, "locale", LOCALE, "groups", content.home().getGroups(),
                "searches", content.home().getSearches(),
                "sections", sections, "looks", looks);
    }

    private Object section (Section section, Campaign festival) {
        Map<String, Object> data = new LinkedHashMap<>(section.getData() == null ? Map.of() : section.getData());
        for (String field : ContentRules.pictureFields(section.getType())) {
            data.computeIfPresent(field, (name, picture) -> picture((String) picture));
        }
        Show show = section.getShow() == null ? new Show() : section.getShow();
        String from = show.getFrom() == null && festival != null ? festival.getFrom() : show.getFrom();
        String to = show.getTo() == null && festival != null ? festival.getTo() : show.getTo();
        boolean hasOwn = festival == null || show.getCountries() != null || show.getNotIn() != null;
        Map<String, Object> when = object("from", from, "to", to, "who", show.getWho(), "minApp", show.getMinApp(),
                "countries", hasOwn ? show.getCountries() : festival.getCountries(), "notIn", hasOwn ? show.getNotIn() : festival.getNotIn());
        return object("id", section.getId(), "type", section.getType(), "v", section.getV(), "data", data,
                "show", when.isEmpty() ? null : when);
    }

    private Object look (Campaign festival) {
        Look look = festival.getLook();
        return object("id", festival.getId(), "name", festival.getName(), "from", festival.getFrom(), "to", festival.getTo(),
                "countries", festival.getCountries(), "notIn", festival.getNotIn(),
                "background", look.getBackground(), "accent", look.getAccent(), "second", look.getSecond(),
                "header", look.getHeader() == null ? null : picture(look.getHeader()), "animation", look.getAnimation());
    }

    private Map<String, Object> catalog () {
        List<String> groups = content.home().getGroups();
        Map<String, Object> effects = new LinkedHashMap<>();
        content.effects().values().stream().filter(Effect::isReady)
                .sorted(Comparator.<Effect>comparingInt(effect -> groups.indexOf(effect.getGroup()))
                        .thenComparingInt(Effect::getOrder).thenComparing(Effect::getId))
                .forEach(effect -> effects.put(effect.getId(), effect(effect)));
        return object("contract", ContentConfig.CONTRACT, "locale", LOCALE, "effects", effects);
    }

    private Object effect (Effect effect) {
        return object("v", 1, "title", effect.getTitle(), "line", effect.getLine(), "group", effect.getGroup(),
                "kind", effect.getKind(), "credits", effect.getCredits(), "from", lowestPrice(effect),
                "seconds", effect.getSeconds(), "sound", effect.getSound(), "adults", effect.isAdultsOnly() ? true : null,
                "free", effect.isFree() ? true : null, "search", effect.getSearch().isEmpty() ? null : effect.getSearch(),
                "still", effect.isStill() ? true : null, "season", season(effect),
                "media", media(effect), "form", effect.getForm().stream().map(this::piece).toList());
    }

    /** Phones get the dates themselves, because nothing else about a season is for them. */
    private Object season (Effect effect) {
        if (effect.getSeason() == null || content.home() == null || content.home().getSeasons() == null) {
            return null;
        }
        return content.home().getSeasons().stream().filter(season -> effect.getSeason().equals(season.getId())).findFirst()
                .map(season -> season.getWindows().stream()
                        .map(window -> object("from", window.getFrom(), "to", window.getTo(), "countries", window.getCountries())).toList()).orElse(null);
    }

    private static Integer lowestPrice (Effect effect) {
        return effect.getForm().stream().filter(ContentRules::hasPrices)
                .flatMap(piece -> piece.getOptions().stream()).map(Option::getCredits)
                .min(Comparator.naturalOrder()).filter(price -> price < effect.getCredits()).orElse(null);
    }

    private Object media (Effect effect) {
        MediaAsset poster = content.media().get("fx/" + effect.getId() + "/poster");
        return object("poster", poster.getKey(), "blur", poster.getBlur(), "ratio", ratio(poster), "focus", poster.getFocus(),
                "large", file(effect, "large"), "loop", file(effect, "loop"), "full", file(effect, "full"),
                "before", file(effect, "before"), "same", effect.isSameFrame() ? true : null);
    }

    private String file (Effect effect, String name) {
        MediaAsset asset = content.media().get("fx/" + effect.getId() + "/" + name);
        return asset == null ? null : asset.getKey();
    }

    private Object piece (FormPiece piece) {
        return object("type", piece.getType(), "v", piece.getV(), "key", piece.getKey(), "label", piece.getLabel(),
                "hint", piece.getHint(), "subject", piece.getSubject(), "frame", piece.getFrame(), "max", piece.getMax(),
                "optional", piece.getOptional(), "options", piece.getOptions() == null ? null : piece.getOptions().stream()
                        .map(option -> object("id", option.getId(), "label", option.getLabel(), "credits", option.getCredits(),
                                "seconds", option.getSeconds(), "picture", option.getPicture() == null ? null : picture(option.getPicture()))).toList());
    }

    private Map<String, Object> store () {
        List<Object> packs = new ArrayList<>();
        content.store().getPacks().forEach(pack -> packs.add(object("productId", pack.getProductId(), "credits", pack.getCredits(),
                "badge", pack.getBadge(), "line", pack.getLine())));
        List<Object> models = new ArrayList<>();
        content.models().values().stream().filter(AiModel::isShown)
                .sorted(Comparator.comparingInt(AiModel::getOrder).thenComparing(AiModel::getId))
                .forEach(model -> models.add(object("id", model.getId(), "name", model.getName(), "line", model.getLine(), "badge", model.getBadge(),
                        "kind", model.getKind(), "photo", photo(model), "maxPhotos", model.mostPhotos() == 0 ? null : model.mostPhotos(),
                        "maxWords", model.getMaxWords(), "shapeWithPhoto", model.isShapeWithPhoto() ? true : null,
                        "shapes", model.getShapes().stream().map(shape -> object("id", shape.getId(), "label", shape.getLabel())).toList(),
                        "tiers", model.getTiers().stream().filter(tier -> tier.getCredits() != null).map(ContentBuilder::tier).toList())));
        return object("contract", ContentConfig.CONTRACT, "locale", LOCALE, "title", content.store().getTitle(),
                "line", content.store().getLine(), "packs", packs, "links", links(), "ads", ads(), "models", models);
    }

    private Object links () {
        Links links = content.store().getLinks();
        return links == null ? null : object("terms", links.getTerms(), "privacy", links.getPrivacy(), "help", links.getHelp(),
                "rules", links.getRules(), "companies", links.getCompanies(), "app", StringUtils.trimToNull(links.getApp()));
    }

    private Object ads () {
        Ads ads = content.store().getAds();
        return ads == null ? null : object("home", ads.isHome(), "afterResult", ads.isAfterResult());
    }

    private static Object tier (Tier tier) {
        return object("id", tier.getId(), "label", tier.getLabel(), "credits", tier.getCredits(),
                "seconds", tier.getSeconds(), "sound", tier.isSound() ? true : null);
    }

    /** Tells the app whether to ask for a photo. */
    private static String photo (AiModel model) {
        if (StringUtils.isBlank(model.getEndpoint())) {
            return "none";
        }
        return StringUtils.isBlank(model.getTextEndpoint()) ? "required" : "optional";
    }

    private Object picture (String name) {
        MediaAsset asset = content.media().get(name);
        return object("url", asset.getKey(), "blur", asset.getBlur(), "ratio", ratio(asset), "focus", asset.getFocus());
    }

    private static double ratio (MediaAsset asset) {
        return Math.round(1000.0 * asset.getWidth() / asset.getHeight()) / 1000.0;
    }

    /** Keeps the order and leaves out what is empty. */
    private static Map<String, Object> object (Object... namesAndValues) {
        Map<String, Object> object = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            if (namesAndValues[i + 1] != null) {
                object.put((String) namesAndValues[i], namesAndValues[i + 1]);
            }
        }
        return object;
    }
}
