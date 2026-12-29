package com.av.pixel.content;

import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Campaign;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.FormPiece;
import com.av.pixel.content.draft.HomeLayout;
import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.content.draft.StorePage;
import com.av.pixel.dao.Packages;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.Refusal;
import com.av.pixel.payments.PackHistory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.AllArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Saves and reads what is being edited. Nothing here reaches a phone before Publish. */
@Service
@AllArgsConstructor
public class ContentDrafts {

    private static final Map<String, Class<?>> REMOVABLE = Map.of("effects", Effect.class, "models", AiModel.class, "campaigns", Campaign.class);
    private static final Set<String> PARTS = Set.of("effects", "models", "home", "campaigns", "store");

    private static final Kind<Effect> EFFECTS = new Kind<>("effects", "effect", Effect.class, Effect::getId, Effect::getUpdated, Effect::setUpdated);
    private static final Kind<AiModel> MODELS = new Kind<>("models", "model", AiModel.class, AiModel::getId, AiModel::getUpdated, AiModel::setUpdated);
    private static final Kind<Campaign> CAMPAIGNS = new Kind<>("campaigns", "festival", Campaign.class, Campaign::getId, Campaign::getUpdated, Campaign::setUpdated);
    private static final Kind<HomeLayout> HOME = new Kind<>("home", "", HomeLayout.class, HomeLayout::getId, HomeLayout::getUpdated, HomeLayout::setUpdated);
    private static final Kind<StorePage> STORE = new Kind<>("store", "", StorePage.class, StorePage::getId, StorePage::getUpdated, StorePage::setUpdated);

    /** How often a save begins again when somebody else was faster and it still may go on. */
    private static final int ATTEMPTS = 5;
    /** The names of its files must hold the id, see MediaService */
    private static final int LONGEST_COPY_ID = 40;

    private final MongoTemplate mongoTemplate;
    private final AdminLog adminLog;

    public Content read () {
        return new Content(all(Effect.class, Effect::getId, "order"), all(AiModel.class, AiModel::getId, "order"),
                mongoTemplate.findById(HomeLayout.HOME, HomeLayout.class), all(Campaign.class, Campaign::getId, "from"),
                mongoTemplate.findById(StorePage.STORE, StorePage.class), all(MediaAsset.class, MediaAsset::getId, "_id"), packCredits());
    }

    /** @param word how the record of changes calls it */
    private record Kind<T> (String part, String word, Class<T> type, Function<T, String> id, Function<T, Date> updated, BiConsumer<T, Date> stamp) {
    }

    /**
     * @param seen     the time of the version that was changed, or null when the sender knows none
     * @param withTest the record brings its own approval, because it comes from the server itself
     */
    private record Row<T> (Kind<T> kind, T record, Date seen, boolean withTest) {

        String id () {
            return kind.id().apply(record);
        }
    }

    public record Place (String part, String id) {
    }

    /** @param updated the new time of all of them. It has to be sent back with the next change */
    public record Saved (List<Place> saved, Date updated) {
    }

    /** For scripts, which may write over everything. */
    public Saved save (JsonNode parts) {
        return save(parts, true);
    }

    /**
     * Saves any of: effects, models, campaigns (lists), home and store. A record is replaced as a whole. If one is
     * written wrongly, or was changed by somebody else, none of them is saved.
     * <p>
     * A record with a time in {@code updated} is only saved while that is still its time in the database.
     *
     * @param over whether a record without {@code updated} may replace one that is there. Otherwise it has to be new.
     */
    public Saved save (JsonNode parts, boolean over) {
        List<Row<?>> rows = rows(parts);
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            Date time = trySave(rows, over);
            if (time != null) {
                adminLog.write(AdminLog.SAVE, rows.stream().map(row -> (row.kind().word() + " " + row.id()).trim()).collect(Collectors.joining(", ")));
                return new Saved(rows.stream().map(row -> new Place(row.kind().part(), row.id())).toList(), time);
            }
        }
        throw new Error(HttpStatus.CONFLICT, "Somebody else is changing the same drafts right now. Please try again");
    }

    private List<Row<?>> rows (JsonNode parts) {
        if (!parts.isObject() || parts.isEmpty()) {
            throw new Error(HttpStatus.BAD_REQUEST, "Send an object with any of " + PARTS);
        }
        parts.fieldNames().forEachRemaining(name -> {
            if (!PARTS.contains(name)) {
                throw new Error(HttpStatus.BAD_REQUEST, "Unknown part " + name);
            }
        });
        List<Row<?>> rows = new ArrayList<>();
        rows.addAll(list(parts, EFFECTS));
        rows.addAll(list(parts, MODELS));
        rows.addAll(list(parts, CAMPAIGNS));
        if (parts.has("home")) {
            rows.add(row(HOME, ContentJson.convert(parts.get("home"), HomeLayout.class, "home").setId(HomeLayout.HOME)));
        }
        if (parts.has("store")) {
            rows.add(row(STORE, ContentJson.convert(parts.get("store"), StorePage.class, "store").setId(StorePage.STORE)));
        }
        return rows;
    }

    /** @return the time of the new records, or null when somebody else changed one while we were writing. Then nothing is saved */
    private Date trySave (List<Row<?>> rows, boolean over) {
        List<Object> before = new ArrayList<>();
        Date time = new Date();
        for (Row<?> row : rows) {
            Object there = compare(row, over);
            before.add(there);
            Date last = updated(row, there);
            // Another server may have a clock that is ahead of ours
            if (last != null && !last.before(time)) {
                time = new Date(last.getTime() + 1);
            }
        }
        int done = 0;
        try {
            while (done < rows.size() && write(rows.get(done), before.get(done), time)) {
                done++;
            }
        } finally {
            if (done < rows.size()) {
                for (int i = done - 1; i >= 0; i--) {
                    undo(rows.get(i), before.get(i), time);
                }
            }
        }
        return done == rows.size() ? time : null;
    }

    private static <T> Date updated (Row<T> row, Object there) {
        return there == null ? null : row.kind().updated().apply(row.kind().type().cast(there));
    }

    /** @return the record that is there now, or null. Refuses when the sender did not know it like that */
    private <T> T compare (Row<T> row, boolean over) {
        T there = mongoTemplate.findById(row.id(), row.kind().type());
        Date last = updated(row, there);
        if (row.seen() != null && !row.seen().equals(last)) {
            throw conflict("changed", "Somebody else changed this.", row, last);
        }
        if (row.seen() == null && there != null && !over) {
            throw conflict("there", "This id is used already.", row, last);
        }
        return there;
    }

    private static Refusal conflict (String code, String text, Row<?> row, Date last) {
        Refusal refusal = new Refusal(HttpStatus.CONFLICT, code, text).with("part", row.kind().part()).with("id", row.id());
        refusal.getData().put("updated", last);
        return refusal;
    }

    private <T> boolean write (Row<T> row, Object there, Date time) {
        T record = row.record();
        row.kind().stamp().accept(record, time);
        Criteria same = Criteria.where("_id").is(row.id()).and("updated").is(updated(row, there));
        if (record instanceof Effect effect) {
            // Only the server says that a recipe was tested. The mark itself stops counting when the recipe changes.
            Effect old = (Effect) there;
            if (!row.withTest()) {
                effect.setTestedRecipe(old == null ? null : old.getTestedRecipe());
                effect.setTestedAt(old == null ? null : old.getTestedAt());
            }
            // An approval at this very moment does not change the time, and must not get lost.
            same.and("testedRecipe").is(old == null ? null : old.getTestedRecipe());
        }
        if (there != null) {
            return mongoTemplate.findAndReplace(Query.query(same), record) != null;
        }
        try {
            mongoTemplate.insert(record);
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    /** Only while it is still ours. */
    private void undo (Row<?> row, Object there, Date time) {
        Query ours = Query.query(Criteria.where("_id").is(row.id()).and("updated").is(time));
        if (there == null) {
            mongoTemplate.remove(ours, row.kind().type());
        } else {
            mongoTemplate.findAndReplace(ours, there);
        }
    }

    /**
     * Makes a new effect from another one, with its pictures and clips. It is not ready and nobody has tested it.
     *
     * @return the new one, as it is in the database
     */
    public Effect copy (String from, String id, String title) {
        if (id == null || id.length() > LONGEST_COPY_ID || !ContentRules.ID.matcher(id).matches()) {
            throw new Error(HttpStatus.BAD_REQUEST, "The new id must have at most " + LONGEST_COPY_ID + " small letters, digits and single -");
        }
        if (title == null || title.isBlank()) {
            throw new Error(HttpStatus.BAD_REQUEST, "The new effect needs a title");
        }
        Effect effect = mongoTemplate.findById(from, Effect.class);
        if (effect == null) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no effect " + from);
        }
        Date now = new Date();
        String oldFiles = files(from), newFiles = files(id);
        effect.setId(id).setTitle(title.trim()).setReady(false).setTestedRecipe(null).setTestedAt(null).setUpdated(now)
                .setOrder(lastOrder(effect.getGroup()) + 10);
        (effect.getForm() == null ? List.<FormPiece>of() : effect.getForm()).stream().map(FormPiece::getOptions).filter(Objects::nonNull).flatMap(List::stream)
                .filter(option -> option.getPicture() != null && option.getPicture().startsWith(oldFiles))
                .forEach(option -> option.setPicture(newFiles + option.getPicture().substring(oldFiles.length())));
        try {
            mongoTemplate.insert(effect);
        } catch (DuplicateKeyException e) {
            Effect there = mongoTemplate.findById(id, Effect.class);
            throw conflict("there", "This id is used already.", row(EFFECTS, effect), there == null ? null : there.getUpdated());
        }
        // Left from an effect that had this id before
        mongoTemplate.remove(filesOf(id), MediaAsset.class);
        mongoTemplate.find(filesOf(from), MediaAsset.class).forEach(asset ->
                mongoTemplate.save(asset.setId(newFiles + asset.getId().substring(oldFiles.length())).setUpdated(now)));
        adminLog.write("copy effect", from + " to " + id);
        return effect;
    }

    private int lastOrder (String group) {
        Effect last = mongoTemplate.findOne(Query.query(Criteria.where("group").is(group)).with(Sort.by(Sort.Direction.DESC, "order")), Effect.class);
        return last == null ? 0 : last.getOrder();
    }

    private static String files (String effectId) {
        return "fx/" + effectId + "/";
    }

    private static Query filesOf (String effectId) {
        return Query.query(Criteria.where("_id").regex("^" + Pattern.quote(files(effectId))));
    }

    /** @param changed in plain words. Empty when the drafts are like that already, then there is no time either */
    public record Restored (List<String> changed, Date updated) {
    }

    /** What is not in the version but ready now, stays as a draft that is not ready. Other drafts that are not ready stay as they are. */
    private class Restore {

        private final Content now = read();
        private final ContentVersion version;
        private final List<Row<?>> rows = new ArrayList<>();
        private final Map<String, MediaAsset> media = new LinkedHashMap<>();
        private final Set<String> tooMany = new LinkedHashSet<>();
        private final Set<String> changed = new LinkedHashSet<>();

        Restore (ContentVersion version, String seen) {
            this.version = version;
            if (!now.fingerprint().equals(seen)) {
                throw new Error(HttpStatus.CONFLICT, "The drafts changed after you looked at them. Look at the preview again");
            }
            version.getEffects().values().forEach(effect -> {
                Effect there = now.effects().get(effect.getId());
                String recipe = version.getRecipes().get(effect.getId());
                if (there != null && recipe != null && recipe.equals(there.getTestedRecipe())) {
                    // Somebody approved it after that Publish
                    effect.setTestedRecipe(recipe).setTestedAt(there.getTestedAt());
                }
                put(EFFECTS, effect, there, "Effect " + effect.getId());
            });
            now.effects().values().stream().filter(effect -> effect.isReady() && !version.getEffects().containsKey(effect.getId()))
                    .forEach(effect -> notReady(EFFECTS, effect.setReady(false), "Effect " + effect.getId()));
            version.getModels().values().forEach(model -> put(MODELS, model, now.models().get(model.getId()), "Model " + model.getId()));
            now.models().values().stream().filter(model -> model.isReady() && !version.getModels().containsKey(model.getId()))
                    .forEach(model -> notReady(MODELS, model.setReady(false), "Model " + model.getId()));
            put(HOME, version.getHome(), now.home(), "Home");
            Map<String, Campaign> festivals = version.getCampaigns() == null ? Map.of() : version.getCampaigns();
            festivals.values().stream().filter(festival -> festival.isReady() || !now.campaigns().containsKey(festival.getId())
                            || now.campaigns().get(festival.getId()).isReady())
                    .forEach(festival -> put(CAMPAIGNS, festival, now.campaigns().get(festival.getId()), "Festival " + festival.getId()));
            now.campaigns().values().stream().filter(festival -> festival.isReady() && !festivals.containsKey(festival.getId()))
                    .forEach(festival -> notReady(CAMPAIGNS, festival.setReady(false), "Festival " + festival.getId()));
            put(STORE, version.getStore(), now.store(), "Credits page");
            files();
        }

        private <T> void put (Kind<T> kind, T record, T there, String name) {
            if (there == null || !content(record).equals(content(there))) {
                rows.add(new Row<>(kind, record, there == null ? null : kind.updated().apply(there), true));
                changed.add(name);
            }
        }

        private <T> void notReady (Kind<T> kind, T there, String name) {
            rows.add(new Row<>(kind, there, kind.updated().apply(there), true));
            changed.add(name);
        }

        /** The files of its effects, and the pictures and clips that the version names. Those of other drafts stay. */
        private void files () {
            String used = ContentJson.write(List.of(version.getEffects().values(), version.getHome(),
                    version.getCampaigns() == null ? List.of() : version.getCampaigns().values().stream().filter(Campaign::isReady).toList()));
            (version.getMedia() == null ? Map.<String, MediaAsset>of() : version.getMedia()).forEach((name, asset) -> {
                String effect = effectOf(name);
                MediaAsset there = now.media().get(name);
                if ((effect != null || used.contains('"' + name + '"')) && (there == null || !content(asset).equals(content(there)))) {
                    media.put(name, asset);
                    changed.add(effect != null ? "Effect " + effect : (asset.isHidden() ? "Clip " : "Picture ") + name);
                }
            });
            // A clip that was added later would play instead of the picture
            now.media().keySet().stream().filter(name -> effectOf(name) != null && (version.getMedia() == null || !version.getMedia().containsKey(name)))
                    .forEach(name -> {
                        tooMany.add(name);
                        changed.add("Effect " + effectOf(name));
                    });
        }

        /** @return the effect of the version that this file is a sample of, or null */
        private String effectOf (String media) {
            return MediaService.SAMPLES.stream().filter(sample -> media.startsWith("fx/") && media.endsWith("/" + sample))
                    .map(sample -> media.substring(3, media.length() - sample.length() - 1)).filter(version.getEffects()::containsKey).findFirst().orElse(null);
        }

        private static JsonNode content (Object record) {
            return ((ObjectNode) ContentJson.read(ContentJson.write(record))).without(List.of("updated", "testedRecipe", "testedAt"));
        }
    }

    /**
     * Writes the drafts of a version over those of today. Nothing is deleted, and all or none of the records are saved.
     *
     * @param seen the fingerprint of the drafts that somebody looked at
     */
    Restored restore (ContentVersion version, String seen) {
        Restore restore = new Restore(version, seen);
        if (restore.changed.isEmpty()) {
            return new Restored(List.of(), null);
        }
        Date time = trySave(restore.rows, true);
        if (time == null) {
            throw new Error(HttpStatus.CONFLICT, "Somebody else is changing the drafts right now. Look at the preview again");
        }
        restore.media.values().forEach(asset -> mongoTemplate.save(asset.setUpdated(time)));
        if (!restore.tooMany.isEmpty()) {
            mongoTemplate.remove(Query.query(Criteria.where("_id").in(restore.tooMany)), MediaAsset.class);
        }
        List<String> changed = List.copyOf(restore.changed);
        adminLog.write("put drafts back", version.getId() + ": " + String.join(", ", changed));
        return new Restored(changed, time);
    }

    /** Removes a draft. Published versions keep their own copy. */
    public void remove (String part, String id) {
        Class<?> type = REMOVABLE.get(part);
        if (type == null || mongoTemplate.remove(Query.query(Criteria.where("_id").is(id)), type).getDeletedCount() == 0) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no draft " + id);
        }
        adminLog.write("remove draft", part + " " + id);
    }

    /**
     * A person looked at real results and approves them.
     *
     * @param recipe the fingerprint that came with those results. When the draft was changed after they were made, it
     *               does not match and the approval is refused.
     */
    public void approve (String effectId, String recipe) {
        Content content = read();
        Effect effect = content.effects().get(effectId);
        if (effect == null || effect.getRecipe() == null) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no effect " + effectId + " with a recipe");
        }
        if (!ContentCheck.fingerprint(effect, content).equals(recipe)) {
            throw new Error(HttpStatus.CONFLICT, "The recipe of " + effectId + " was changed after this result was made. Make a new one and look at that");
        }
        mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(effectId)),
                new Update().set("testedRecipe", recipe).set("testedAt", new Date()), Effect.class);
        adminLog.write("approve effect", effectId + " " + recipe);
    }

    /** Somebody called the result not good after all. A newer approval of another recipe stays. */
    public void takeBack (String effectId, String recipe) {
        if (mongoTemplate.updateFirst(Query.query(Criteria.where("_id").is(effectId).and("testedRecipe").is(recipe)),
                new Update().unset("testedRecipe").unset("testedAt"), Effect.class).getModifiedCount() > 0) {
            adminLog.write("take approval back", effectId + " " + recipe);
        }
    }

    private Map<String, Integer> packCredits () {
        Map<String, Integer> credits = new HashMap<>();
        mongoTemplate.find(Query.query(Criteria.where("deleted").ne(true)), Packages.class).forEach(pack -> credits.put(pack.getPackageId(), pack.getCredits()));
        // The same order as in Packs, which pays them out
        mongoTemplate.findAll(PackHistory.class).forEach(pack -> credits.put(pack.getId(), pack.getCredits()));
        return credits;
    }

    private <T> Map<String, T> all (Class<T> type, Function<T, String> id, String order) {
        Map<String, T> records = new LinkedHashMap<>();
        mongoTemplate.find(new Query().with(Sort.by(order, "_id")), type).forEach(record -> records.put(id.apply(record), record));
        return records;
    }

    private static <T> List<Row<T>> list (JsonNode parts, Kind<T> kind) {
        String name = kind.part();
        if (!parts.has(name)) {
            return List.of();
        }
        if (!parts.get(name).isArray()) {
            throw new Error(HttpStatus.BAD_REQUEST, name + " must be a list");
        }
        List<Row<T>> rows = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (JsonNode node : parts.get(name)) {
            String recordId = node.path("id").asText();
            if (!ContentRules.ID.matcher(recordId).matches() || !ids.add(recordId)) {
                throw new Error(HttpStatus.BAD_REQUEST, name + ": the id '" + recordId + "' is not valid or is there twice");
            }
            checkNames(node, name + " " + recordId);
            rows.add(row(kind, ContentJson.convert(node, kind.type(), name + " " + recordId)));
        }
        // Always in the same order, so that of two saves at the same moment one gets through completely
        rows.sort(Comparator.comparing(Row::id));
        return rows;
    }

    private static <T> Row<T> row (Kind<T> kind, T record) {
        return new Row<>(kind, record, kind.updated().apply(record), false);
    }

    /** The database gives dots and dollar signs in names a special meaning. */
    private static void checkNames (JsonNode node, String where) {
        node.fieldNames().forEachRemaining(field -> {
            if (field.isEmpty() || field.contains(".") || field.startsWith("$")) {
                throw new Error(HttpStatus.BAD_REQUEST, where + ": the name '" + field + "' is not allowed");
            }
        });
        node.forEach(child -> checkNames(child, where));
    }
}
