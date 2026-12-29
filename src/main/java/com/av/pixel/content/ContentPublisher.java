package com.av.pixel.content;

import com.av.pixel.content.ContentDrafts.Restored;
import com.av.pixel.content.ContentVersion.PublishedFile;
import com.av.pixel.content.Problems.Problem;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.Recipe.Step;
import com.av.pixel.content.draft.StorePage.Pack;
import com.av.pixel.exception.Error;
import com.av.pixel.payments.DeviceCheck;
import com.av.pixel.payments.Packs;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Publish and go back. Files are written first and never changed. Then one step in the database makes them live, and
 * the manifest, the only file that changes, is written as a copy of that. If the last part fails, {@link #repair}
 * finishes it within a minute.
 */
@Service
@Slf4j
public class ContentPublisher {

    private static final String JSON = "application/json";
    private static final int KEEP_PAST = 50;
    /** What can be switched off as a whole, and its field in ContentState */
    private static final Map<String, String> WHOLE = Map.of("making", "offMaking", "free", "offFree", "ads", "offAds",
            "consent", "offConsent");
    private static final Pattern MEDIA = Pattern.compile("\"(media/[^\"]+)\"");

    private final ContentConfig config;
    private final ContentDrafts drafts;
    private final MongoTemplate mongoTemplate;
    private final AdminLog adminLog;
    private final DeviceCheck deviceCheck;
    private final Clock clock;
    private volatile Offer offer;

    @Autowired
    public ContentPublisher (ContentConfig config, ContentDrafts drafts, MongoTemplate mongoTemplate, AdminLog adminLog, DeviceCheck deviceCheck) {
        this(config, drafts, mongoTemplate, adminLog, deviceCheck, Clock.systemUTC());
    }

    ContentPublisher (ContentConfig config, ContentDrafts drafts, MongoTemplate mongoTemplate, AdminLog adminLog, DeviceCheck deviceCheck, Clock clock) {
        this.config = config;
        this.drafts = drafts;
        this.mongoTemplate = mongoTemplate;
        this.adminLog = adminLog;
        this.deviceCheck = deviceCheck;
        this.clock = clock;
    }

    /**
     * @param drafts  has to be sent along with Publish, which then sends exactly this and nothing newer
     * @param changes compared with the live version, empty when there is nothing to publish
     * @param problems errors and warnings again, with the place they belong to
     * @param recipes the fingerprint of each effect's recipe
     */
    public record Preview (int live, String drafts, List<String> errors, List<String> warnings, List<Problem> problems, List<String> changes,
                           Map<String, Integer> margins, Map<String, String> files, Map<String, String> recipes) {
    }

    /** @param onPhones false when the manifest could not be written yet. The server keeps trying. */
    public record Published (boolean changed, int version, long serial, boolean onPhones, List<String> changes, List<String> warnings) {
    }

    public Preview preview () {
        ContentState state = state();
        Content all = drafts.read();
        // Also of models that are not ready: putting the drafts back writes over them too
        String print = all.fingerprint();
        Content content = all.withReadyModels();
        ContentCheck.Result check = ContentCheck.run(content, config.isLive(), now());
        if (!check.problems().isFine()) {
            return new Preview(state.getLive(), print, check.problems().getErrors(), check.problems().getWarnings(),
                    check.problems().getAll(), List.of(), check.margins(), Map.of(), Map.of());
        }
        Map<String, String> files = ContentBuilder.build(content, now());
        Map<String, Effect> effects = readyEffects(content);
        List<String> changes = ContentChanges.between(version(state.getLive()), files, effects, content.models(), clips(content, effects));
        return new Preview(state.getLive(), print, List.of(), check.problems().getWarnings(), check.problems().getAll(), changes,
                check.margins(), files, recipes(content, effects));
    }

    /** @param seen the value of {@code drafts} from the preview somebody looked at */
    public Published publish (String seen, String note) {
        config.store();
        // The state comes first: whoever publishes after this moment makes goLive refuse.
        ContentState state = state();
        Content all = drafts.read();
        Content content = all.withReadyModels();
        if (!all.fingerprint().equals(seen)) {
            throw new Error(HttpStatus.CONFLICT, "The drafts changed after you looked at them. Look at the preview again");
        }
        ContentCheck.Result check = ContentCheck.run(content, config.isLive(), now());
        if (!check.problems().isFine()) {
            List<String> errors = check.problems().getErrors();
            throw new Error(HttpStatus.UNPROCESSABLE_ENTITY, "Not published. To fix first (" + errors.size() + "): "
                    + String.join("; ", errors.subList(0, Math.min(5, errors.size()))), errors);
        }
        Map<String, String> json = ContentBuilder.build(content, now());
        Map<String, Effect> effects = readyEffects(content);
        ContentVersion live = version(state.getLive());
        Map<String, String> clips = clips(content, effects);
        List<String> changes = ContentChanges.between(live, json, effects, content.models(), clips);
        if (changes.isEmpty()) {
            return new Published(false, state.getLive(), state.getSerial(), syncManifest(), changes, check.problems().getWarnings());
        }

        Map<String, PublishedFile> files = new LinkedHashMap<>();
        json.forEach((name, text) -> files.put(name, file(name, text)));
        mediaIsThere(json, live, clips);
        writeFiles(files);

        int number = nextNumber();
        mongoTemplate.insert(new ContentVersion().setId(ContentVersion.id(config.getChannel(), number)).setChannel(config.getChannel())
                .setNumber(number).setCreated(Date.from(clock.instant())).setNote(note).setChanges(changes).setFiles(files)
                .setEffects(effects).setModels(content.models()).setClips(clips).setRecipes(recipes(content, effects))
                .setHome(content.home()).setStore(content.store()).setCampaigns(content.campaigns()).setMedia(content.media()));

        List<Integer> past = new ArrayList<>(state.getPast());
        if (state.getLive() > 0) {
            past.add(state.getLive());
        }
        keepPacks(content.store().getPacks());
        ContentState after = goLive(state.getLive(), number, past.subList(Math.max(0, past.size() - KEEP_PAST), past.size()));
        adminLog.write("publish", ContentVersion.id(config.getChannel(), number) + ": " + String.join("; ", changes));
        return new Published(true, number, after.getSerial(), syncManifest(), changes, check.problems().getWarnings());
    }

    /**
     * Makes an earlier version live again, with its prompts and prices. Drafts are not touched, so the next Publish
     * would bring the unwanted change back unless it is corrected there first. {@link #preview} shows it.
     *
     * @param from the version that is live according to the person, so a double press goes back only once
     * @param to   any version that was live before, or empty for the last one
     */
    public Published goBack (int from, Integer to) {
        config.store();
        ContentState state = state();
        if (state.getLive() != from) {
            throw new Error(HttpStatus.CONFLICT, "Version " + state.getLive() + " is live now, not " + from);
        }
        List<Integer> past = new ArrayList<>(state.getPast());
        if (to == null && past.isEmpty()) {
            throw new Error(HttpStatus.CONFLICT, "There is no earlier version");
        }
        int number = to == null ? past.getLast() : to;
        ContentVersion target = version(number);
        if (target == null || number == from || !past.contains(number) && !state.getWasLive().contains(number)) {
            throw new Error(HttpStatus.CONFLICT, "Version " + number + " was not live before");
        }
        int index = past.lastIndexOf(number);
        if (index >= 0) {
            past = past.subList(0, index);
        } else {
            past.add(from);
        }
        writeFiles(target.getFiles());
        ContentState after = goLive(from, number, past);
        adminLog.write("go back", config.getChannel() + ": from version " + state.getLive() + " to " + target.getNumber());
        return new Published(true, target.getNumber(), after.getSerial(), syncManifest(),
                List.of("Version " + target.getNumber() + " is live again instead of " + state.getLive()), List.of());
    }

    /**
     * Brings the drafts back to a version, for example after {@link #goBack}, so that the next Publish does not bring the
     * unwanted change back. Phones notice nothing.
     *
     * @param seen the value of {@code drafts} from the preview somebody looked at, so nobody loses something newer
     */
    public Restored restoreDrafts (int number, String seen) {
        ContentVersion version = mongoTemplate.findById(ContentVersion.id(config.getChannel(), number), ContentVersion.class);
        if (version == null) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no version " + number);
        }
        if (version.getHome() == null || version.getStore() == null) {
            throw new Error(HttpStatus.CONFLICT, "Version " + number + " is too old. It does not know its drafts");
        }
        return drafts.restore(version, seen);
    }

    /** Switches one effect or model off or on at once, without a Publish. */
    public Published turn (String part, String id, boolean on) {
        config.store();
        String list = switch (part) {
            case "effects" -> "offEffects";
            case "models" -> "offModels";
            default -> throw new Error(HttpStatus.NOT_FOUND, "Only effects and models can be switched off");
        };
        ContentVersion live = version(state().getLive());
        boolean isLive = live != null && ("effects".equals(part) ? live.getEffects() : live.getModels()).containsKey(id);
        List<String> off = "effects".equals(part) ? state().getOffEffects() : state().getOffModels();
        // What was taken out while it was off can come back later, so it must be possible to switch it on
        if (!isLive && !(on && off.contains(id))) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no live " + part + " " + id);
        }
        Update update = new Update().inc("serial", 1);
        ContentState after = mongoTemplate.findAndModify(mine(), on ? update.pull(list, id) : update.addToSet(list, id),
                FindAndModifyOptions.options().returnNew(true), ContentState.class);
        adminLog.write(on ? "switch on" : "switch off", config.getChannel() + " " + part + " " + id);
        return new Published(true, after.getLive(), after.getSerial(), syncManifest(), List.of(id + (on ? " is on" : " is off")), List.of());
    }

    /**
     * Switches making, the free picture, the ads or the sheet that asks for permission off or on, for everybody and at once. Also before the first Publish.
     *
     * @return the state afterwards
     */
    public ContentState turn (String id, boolean on) {
        config.store();
        String field = WHOLE.get(id);
        if (field == null) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no switch " + id);
        }
        ContentState after = mongoTemplate.findAndModify(mine(), new Update().set(field, !on).inc("serial", 1),
                FindAndModifyOptions.options().upsert(true).returnNew(true), ContentState.class);
        adminLog.write(on ? "switch on" : "switch off", config.getChannel() + " " + id);
        syncManifest();
        return after;
    }

    /** Newest first, without the files themselves. */
    public List<ContentVersion> versions () {
        Query query = Query.query(Criteria.where("channel").is(config.getChannel())).with(Sort.by(Sort.Direction.DESC, "number")).limit(KEEP_PAST);
        query.fields().exclude("files", "effects", "models", "clips", "recipes").exclude(ContentVersion.DRAFTS);
        return mongoTemplate.find(query, ContentVersion.class);
    }

    public ContentState state () {
        ContentState state = mongoTemplate.findById(config.getChannel(), ContentState.class);
        return state == null ? new ContentState().setId(config.getChannel()) : state;
    }

    /** What the live credits page sells. Empty before the first Publish. */
    public List<Pack> livePacks () {
        Query query = Query.query(Criteria.where("_id").is(ContentVersion.id(config.getChannel(), state().getLive())));
        query.fields().include("store.packs");
        ContentVersion live = mongoTemplate.findOne(query, ContentVersion.class);
        return live == null || live.getStore() == null ? List.of() : live.getStore().getPacks();
    }

    ContentVersion version (int number) {
        if (number == 0) {
            return null;
        }
        Query query = Query.query(Criteria.where("_id").is(ContentVersion.id(config.getChannel(), number)));
        // Read for every item somebody makes, so without the parts that only the admin page needs
        query.fields().exclude(ContentVersion.DRAFTS);
        return mongoTemplate.findOne(query, ContentVersion.class);
    }

    /** Also heals a manifest that an interrupted Publish, another server or a person left wrong. */
    // fixedRate, because all fixedDelay jobs share one thread here and one that hangs would stop this one too
    @Scheduled(fixedRate = 60_000, initialDelay = 15_000)
    public void repair () {
        if (config.isOn()) {
            syncManifest();
        }
    }

    /** Writes the manifest until it matches the database, also when another server changes that at the same moment. */
    private boolean syncManifest () {
        try {
            for (int attempt = 0; attempt < 5; attempt++) {
                ContentState state = state();
                if (state.getLive() == 0) {
                    return false;
                }
                ContentVersion live = version(state.getLive());
                Map<String, PublishedFile> files = files(live, state);
                byte[] wanted = bytes(manifest(state, live, files));
                if (!Arrays.equals(wanted, config.store().get(manifestKey()))) {
                    // The credits file without ads belongs to no version, so nobody wrote it before
                    writeFiles(files);
                    config.store().put(manifestKey(), wanted, JSON, false);
                }
                if (state().getSerial() == state.getSerial()) {
                    return true;
                }
            }
        } catch (Exception e) {
            log.error("[CRITICAL] The content manifest could not be written: {}", e.getMessage());
        }
        return false;
    }

    public String manifestKey () {
        return config.folder() + "manifest.json";
    }

    /** Those of the version. While ads are off, a credits file without them: apps show ads only where it names a place. */
    private Map<String, PublishedFile> files (ContentVersion live, ContentState state) {
        Map<String, PublishedFile> files = new LinkedHashMap<>();
        for (String name : List.of(ContentBuilder.HOME, ContentBuilder.CATALOG, ContentBuilder.STORE)) {
            files.put(name, live.getFiles().get(name));
        }
        if (state.isOffAds()) {
            String text = ContentJson.write(((ObjectNode) ContentJson.read(files.get(ContentBuilder.STORE).getJson())).without("ads"));
            files.put(ContentBuilder.STORE, file(ContentBuilder.STORE, text));
        }
        return files;
    }

    private PublishedFile file (String name, String text) {
        return new PublishedFile().setJson(text).setKey(config.folder() + name + "-" + ContentJson.hash(bytes(text)) + ".json");
    }

    private String manifest (ContentState state, ContentVersion live, Map<String, PublishedFile> published) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("contract", ContentConfig.CONTRACT);
        manifest.put("serial", state.getSerial());
        manifest.put("version", state.getLive());
        Map<String, String> files = new LinkedHashMap<>();
        published.forEach((name, file) -> files.put(name, file.getKey()));
        manifest.put("files", files);
        // Also those that are gone from this version: a phone obeys this list at once, but may still show the content before it.
        TreeSet<String> off = new TreeSet<>(state.getOffEffects());
        live.getEffects().values().stream().filter(effect -> !isAvailable(effect, state)).forEach(effect -> off.add(effect.getId()));
        manifest.put("off", off);
        manifest.put("offFree", live.getEffects().values().stream().filter(effect -> effect.isFree() && !canBeFree(effect, state))
                .map(Effect::getId).collect(Collectors.toCollection(TreeSet::new)));
        manifest.put("offModels", new TreeSet<>(state.getOffModels()));
        if (state.isOffConsent()) {
            manifest.put("offConsent", true);
        }
        return ContentJson.write(manifest);
    }

    /** An effect also stops when one of its models is off and there is no backup that works. */
    static boolean isAvailable (Effect effect, ContentState state) {
        return !state.getOffEffects().contains(effect.getId())
                && (works(effect.getRecipe().getSteps(), state) || !effect.getRecipe().getBackup().isEmpty() && works(effect.getRecipe().getBackup(), state));
    }

    private boolean canBeFree (Effect effect, ContentState state) {
        return effect.isFree() && !state.isOffFree() && deviceCheck.isOn() && works(effect.getRecipe().getFree(), state);
    }

    private record Offer (long serial, boolean isThere) {
    }

    /** Whether anything can be made for free now. Every phone asks for it, so the answer is kept until something changes. */
    public boolean offersFree () {
        ContentState state = state();
        Offer known = offer;
        if (known == null || known.serial() != state.getSerial()) {
            ContentVersion live = version(state.getLive());
            known = new Offer(state.getSerial(), live != null && live.getEffects().values().stream()
                    .anyMatch(effect -> isAvailable(effect, state) && canBeFree(effect, state)));
            offer = known;
        }
        return known.isThere();
    }

    static boolean works (List<Step> steps, ContentState state) {
        return steps.stream().map(Step::getModel).noneMatch(state.getOffModels()::contains);
    }

    /** Media can be missing when it was uploaded through a server with another storage. Files the live version uses are known to be there. */
    private void mediaIsThere (Map<String, String> json, ContentVersion live, Map<String, String> clips) {
        Set<String> keys = mediaKeys(String.join("", json.values()));
        if (live != null) {
            live.getFiles().values().forEach(file -> keys.removeAll(mediaKeys(file.getJson())));
        }
        List<String> missing = new ArrayList<>(keys.parallelStream().filter(key -> !config.store().has(key)).toList());
        clips.values().stream().filter(key -> !config.store().hasPrivate(key)).forEach(missing::add);
        if (!missing.isEmpty()) {
            throw new Error(HttpStatus.CONFLICT, "Not published. These files are not in the storage, upload them again: "
                    + String.join(", ", missing.subList(0, Math.min(5, missing.size()))), missing);
        }
    }

    private static Set<String> mediaKeys (String json) {
        return MEDIA.matcher(json).results().map(match -> match.group(1)).collect(Collectors.toCollection(TreeSet::new));
    }

    private static Map<String, String> clips (Content content, Map<String, Effect> effects) {
        Map<String, String> clips = new LinkedHashMap<>();
        // The clip of a user is no file of ours
        effects.values().forEach(effect -> ContentCheck.privateFiles(effect.getRecipe())
                .forEach(name -> clips.put(name, content.media().get(name).getKey())));
        return clips;
    }

    private static Map<String, String> recipes (Content content, Map<String, Effect> effects) {
        Map<String, String> recipes = new LinkedHashMap<>();
        effects.forEach((id, effect) -> recipes.put(id, ContentCheck.fingerprint(effect, content)));
        return recipes;
    }

    private void writeFiles (Map<String, PublishedFile> files) {
        for (PublishedFile file : files.values()) {
            byte[] body = bytes(file.getJson());
            if (!Arrays.equals(body, config.store().get(file.getKey()))) {
                config.store().put(file.getKey(), body, JSON, true);
                if (!Arrays.equals(body, config.store().get(file.getKey()))) {
                    throw new Error(HttpStatus.BAD_GATEWAY, "The storage did not keep " + file.getKey() + ". Nothing was published");
                }
            }
        }
    }

    /** From now on somebody may buy them, and then they count for ever, whatever the page says later. */
    private void keepPacks (List<Pack> packs) {
        for (Pack pack : packs) {
            int given = Packs.keep(mongoTemplate, pack.getProductId(), pack.getCredits(), Date.from(clock.instant()));
            if (given != pack.getCredits()) {
                throw new Error(HttpStatus.CONFLICT, "Not published. The pack " + pack.getProductId() + " gives " + given
                        + " credits for ever. Another number needs a new product id");
            }
        }
    }

    private int nextNumber () {
        ContentState state = mongoTemplate.findAndModify(mine(), new Update().inc("lastNumber", 1),
                FindAndModifyOptions.options().upsert(true).returnNew(true), ContentState.class);
        return state.getLastNumber();
    }

    /** Only works when nobody else published or went back since we looked. */
    private ContentState goLive (int from, int to, List<Integer> past) {
        Query query = from == 0 ? Query.query(Criteria.where("_id").is(config.getChannel()).and("live").in(0, null))
                : Query.query(Criteria.where("_id").is(config.getChannel()).and("live").is(from));
        ContentState after = mongoTemplate.findAndModify(query, new Update().set("live", to).set("past", past).addToSet("wasLive", to).inc("serial", 1),
                FindAndModifyOptions.options().returnNew(true), ContentState.class);
        if (after == null) {
            throw new Error(HttpStatus.CONFLICT, "Somebody else changed the live version just now. Look again and repeat");
        }
        return after;
    }

    private Query mine () {
        return Query.query(Criteria.where("_id").is(config.getChannel()));
    }

    private static Map<String, Effect> readyEffects (Content content) {
        Map<String, Effect> ready = new LinkedHashMap<>();
        content.effects().values().stream().filter(Effect::isReady).forEach(effect -> ready.put(effect.getId(), effect));
        return ready;
    }

    private LocalDateTime now () {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static byte[] bytes (String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
