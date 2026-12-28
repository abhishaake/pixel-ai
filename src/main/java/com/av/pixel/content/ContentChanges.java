package com.av.pixel.content;

import com.av.pixel.content.ContentVersion.PublishedFile;
import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Effect;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/** Says in plain words what differs from the live version, so nobody publishes a forgotten edit. */
final class ContentChanges {

    private ContentChanges () {
    }

    static List<String> between (ContentVersion live, Map<String, String> files, Map<String, Effect> effects, Map<String, AiModel> models,
                                 Map<String, String> clips) {
        if (live == null) {
            return List.of("First version, with " + effects.size() + " effects");
        }
        List<String> changes = new ArrayList<>();
        JsonNode oldCatalog = file(live, ContentBuilder.CATALOG).path("effects");
        JsonNode newCatalog = ContentJson.read(files.get(ContentBuilder.CATALOG)).path("effects");
        Map<String, Integer> moved = new TreeMap<>();
        effects.forEach((id, effect) -> {
            Effect before = live.getEffects().get(id);
            if (before == null) {
                changes.add("New effect: " + effect.getTitle() + (newCatalog.path(id).has("season") ? ", shown only in its season" : ""));
                return;
            }
            if (before.getCredits() != effect.getCredits()) {
                changes.add(effect.getTitle() + ": " + before.getCredits() + " credits becomes " + effect.getCredits());
            }
            if (!Objects.equals(before.getGroup(), effect.getGroup())) {
                moved.merge(String.valueOf(effect.getGroup()), 1, Integer::sum);
            }
            if (!withoutPriceAndGroup(oldCatalog.path(id)).equals(withoutPriceAndGroup(newCatalog.path(id)))) {
                changes.add(effect.getTitle() + ": its text, form, price options or media changed");
            }
            if (!oldCatalog.path(id).path("season").equals(newCatalog.path(id).path("season"))) {
                changes.add(effect.getTitle() + (newCatalog.path(id).has("season") ? ": the season when it is shown changed" : ": it is shown the whole year now"));
            }
            if (!withoutMusic(before).equals(withoutMusic(effect)) || !clips(effect, live.getClips()).equals(clips(effect, clips))) {
                changes.add(effect.getTitle() + ": its prompt, steps or dance clip changed");
            }
            if (!music(before, live.getClips()).equals(music(effect, clips))) {
                changes.add(effect.getTitle() + ": its music changed");
            }
            if (!checks(before).equals(checks(effect))) {
                changes.add(effect.getTitle() + ": its checks changed");
            }
        });
        // One line for each group, because renaming one touches all its effects
        moved.forEach((group, count) -> changes.add("Now in the group " + group + ": " + count + (count == 1 ? " effect" : " effects")));
        live.getEffects().values().stream().filter(before -> !effects.containsKey(before.getId()))
                .forEach(before -> changes.add("Removed effect: " + before.getTitle()));
        sections(file(live, ContentBuilder.HOME), ContentJson.read(files.get(ContentBuilder.HOME)), changes);
        store(file(live, ContentBuilder.STORE), ContentJson.read(files.get(ContentBuilder.STORE)), changes);
        models.forEach((id, model) -> {
            AiModel before = live.getModels().get(id);
            if (before == null) {
                changes.add("New model: " + model.getName());
            } else if (isChanged(before, model)) {
                changes.add("Model " + model.getName() + ": it changed");
            }
        });
        live.getModels().values().stream().filter(before -> !models.containsKey(before.getId()))
                .forEach(before -> changes.add("Removed model: " + before.getName()));
        if (changes.isEmpty() && !sameFiles(live, files)) {
            changes.add("Only the order changed");
        }
        return changes;
    }

    private static void store (JsonNode before, JsonNode after, List<String> changes) {
        if (!before.path("links").equals(after.path("links"))) {
            changes.add("The links to our pages changed");
        }
        if (!before.path("ads").equals(after.path("ads"))) {
            changes.add("Where phones show ads changed");
        }
        List<String> own = List.of("links", "ads");
        if (!((ObjectNode) before).deepCopy().without(own).equals(((ObjectNode) after).deepCopy().without(own))) {
            changes.add("What phones show of the packs or models changed");
        }
    }

    /**
     * Whether the next Publish would change something about an effect that is live. Says yes when a draft is not finished.
     *
     * @param onPhones what phones have of it now
     */
    static boolean isChanged (Effect before, Map<String, String> clipsBefore, JsonNode onPhones, Effect effect, Content content) {
        Map<String, String> clips = new HashMap<>();
        content.media().forEach((name, asset) -> clips.put(name, asset.getKey()));
        try {
            return before.getOrder() != effect.getOrder() || !onPhones.equals(ContentBuilder.effect(effect, content))
                    || !ContentJson.fingerprint(before.getRecipe()).equals(ContentJson.fingerprint(effect.getRecipe()))
                    || !clips(effect, clipsBefore).equals(clips(effect, clips))
                    || !music(before, clipsBefore).equals(music(effect, clips)) || !checks(before).equals(checks(effect));
        } catch (NullPointerException e) {
            return true;
        }
    }

    static boolean isChanged (AiModel before, AiModel model) {
        return !ContentJson.fingerprint(withoutDate(before)).equals(ContentJson.fingerprint(withoutDate(model)));
    }

    private static JsonNode withoutMusic (Effect effect) {
        return ((ObjectNode) ContentJson.read(ContentJson.write(effect.getRecipe()))).without("music");
    }

    private static JsonNode withoutPriceAndGroup (JsonNode effect) {
        return effect instanceof ObjectNode object ? object.deepCopy().without(List.of("credits", "from", "group", "season")) : effect;
    }

    private static JsonNode withoutDate (AiModel model) {
        return ((ObjectNode) ContentJson.read(ContentJson.write(model))).without("updated");
    }

    private static List<String> clips (Effect effect, Map<String, String> keys) {
        return ContentCheck.allSteps(effect.getRecipe()).stream().filter(step -> step.getClip() != null)
                .map(step -> ContentRules.isFormClip(step.getClip()) ? "form:" + step.getClip() : String.valueOf(keys.get(step.getClip()))).toList();
    }

    /** Its name and its file, because another file can come under the same name. */
    private static List<String> music (Effect effect, Map<String, String> keys) {
        String name = effect.getRecipe().getMusic();
        return name == null ? List.of() : List.of(name, String.valueOf(keys.get(name)));
    }

    /** Phones do not know them, so they are compared here. */
    private static Set<String> checks (Effect effect) {
        return effect.getChecks() == null ? Set.of() : Set.copyOf(effect.getChecks());
    }

    static boolean sameFiles (ContentVersion live, Map<String, String> files) {
        return files.entrySet().stream().allMatch(file -> {
            PublishedFile before = live.getFiles().get(file.getKey());
            return before != null && before.getJson().equals(file.getValue());
        });
    }

    private static void sections (JsonNode before, JsonNode after, List<String> changes) {
        List<String> oldIds = ids(before);
        List<String> newIds = ids(after);
        newIds.stream().filter(id -> !oldIds.contains(id)).forEach(id -> changes.add("Home: new section " + id));
        oldIds.stream().filter(id -> !newIds.contains(id)).forEach(id -> changes.add("Home: section " + id + " is gone"));
        Map<String, JsonNode> oldLooks = looks(before);
        Map<String, JsonNode> newLooks = looks(after);
        newIds.stream().filter(oldIds::contains).forEach(id -> {
            ObjectNode one = (ObjectNode) section(before, id);
            ObjectNode other = (ObjectNode) section(after, id);
            if (!one.deepCopy().without("show").equals(other.deepCopy().without("show"))) {
                changes.add("Home: section " + id + " changed");
            } else if (!one.path("show").equals(other.path("show")) && !isOfItsFestival(one.path("show"), other.path("show"), oldLooks, newLooks)) {
                changes.add("Home: section " + id + ": when, where or to whom it is shown changed");
            }
        });
        if (!oldIds.stream().filter(newIds::contains).toList().equals(newIds.stream().filter(oldIds::contains).toList())) {
            changes.add("Home: the order of sections changed");
        }
        groups(texts(before.path("groups")), texts(after.path("groups")), changes);
        if (!before.path("searches").equals(after.path("searches"))) {
            changes.add("Home: the suggested searches changed");
        }
        looks(oldLooks, newLooks, changes);
    }

    /** A section of a festival has its days and countries. When only those moved along, the festival has a line already. */
    private static boolean isOfItsFestival (JsonNode before, JsonNode after, Map<String, JsonNode> oldLooks, Map<String, JsonNode> newLooks) {
        return newLooks.entrySet().stream().anyMatch(look -> oldLooks.containsKey(look.getKey())
                && Stream.of("from", "to", "who", "minApp", "countries", "notIn").filter(field -> !before.path(field).equals(after.path(field)))
                .allMatch(field -> before.path(field).equals(oldLooks.get(look.getKey()).path(field)) && after.path(field).equals(look.getValue().path(field))));
    }

    private static void groups (List<String> before, List<String> after, List<String> changes) {
        if (before.equals(after)) {
            return;
        }
        List<String> what = new ArrayList<>();
        after.stream().filter(group -> !before.contains(group)).forEach(group -> what.add(group + " is new"));
        before.stream().filter(group -> !after.contains(group)).forEach(group -> what.add(group + " is gone"));
        changes.add("Home: the groups changed: " + (what.isEmpty() ? "another order" : String.join(", ", what)));
    }

    /** Named, because next to several festivals "a look changed" does not say which. */
    private static void looks (Map<String, JsonNode> before, Map<String, JsonNode> after, List<String> changes) {
        after.forEach((id, look) -> {
            if (!before.containsKey(id)) {
                changes.add("Festival " + look.path("name").asText(id) + ": new" + countries(look));
                return;
            }
            JsonNode old = before.get(id);
            if (!countries(old).equals(countries(look))) {
                changes.add("Festival " + look.path("name").asText(id) + ": it is now shown" + (countries(look).isEmpty() ? " in all countries" : countries(look)));
            }
            List<String> where = List.of("countries", "notIn");
            if (!((ObjectNode) old).deepCopy().without(where).equals(((ObjectNode) look).deepCopy().without(where))) {
                changes.add("Festival " + look.path("name").asText(id) + ": its days or its look changed");
            }
        });
        before.forEach((id, look) -> {
            if (!after.containsKey(id)) {
                changes.add("Festival " + look.path("name").asText(id) + ": gone");
            }
        });
        if (after.keySet().equals(before.keySet()) && !List.copyOf(after.keySet()).equals(List.copyOf(before.keySet()))) {
            changes.add("Home: the order of festivals changed");
        }
    }

    private static String countries (JsonNode look) {
        return look.has("countries") ? " in " + String.join(", ", texts(look.path("countries")))
                : look.has("notIn") ? " everywhere but in " + String.join(", ", texts(look.path("notIn"))) : "";
    }

    private static Map<String, JsonNode> looks (JsonNode home) {
        Map<String, JsonNode> looks = new LinkedHashMap<>();
        home.path("looks").forEach(look -> looks.put(look.path("id").asText(), look));
        return looks;
    }

    private static List<String> texts (JsonNode list) {
        List<String> texts = new ArrayList<>();
        list.forEach(text -> texts.add(text.asText()));
        return texts;
    }

    private static List<String> ids (JsonNode home) {
        List<String> ids = new ArrayList<>();
        home.path("sections").forEach(section -> ids.add(section.path("id").asText()));
        return ids;
    }

    private static JsonNode section (JsonNode home, String id) {
        for (JsonNode section : home.path("sections")) {
            if (section.path("id").asText().equals(id)) {
                return section;
            }
        }
        return null;
    }

    static JsonNode file (ContentVersion version, String name) {
        return ContentJson.read(version.getFiles().get(name).getJson());
    }
}
