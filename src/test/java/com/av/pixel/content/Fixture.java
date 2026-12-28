package com.av.pixel.content;

import com.av.pixel.content.draft.AiModel;
import com.av.pixel.content.draft.Campaign;
import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.HomeLayout;
import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.content.draft.StorePage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Four small effects, two models and a Home, all correct. Tests break one thing at a time. */
final class Fixture {

    private static final ObjectMapper JSON = new ObjectMapper();

    private Fixture () {
    }

    static ObjectNode json () {
        try {
            return (ObjectNode) JSON.readTree(file("small.json"));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] file (String name) throws IOException {
        try (InputStream in = Fixture.class.getResourceAsStream("/content/" + name)) {
            return in.readAllBytes();
        }
    }

    /** The fourth effect copies the moves of a clip that the user adds. */
    static ObjectNode withClip () {
        ObjectNode json = with(json(), "/models/1/clipField", "\"video_url\"");
        with(json, "/effects/3/adultsOnly", "true");
        with(json, "/effects/3/recipe/steps/0/clip", "\"moves\"");
        with(json, "/effects/3/form/-", "{\"type\":\"clip\",\"key\":\"moves\",\"label\":\"A dance to copy\",\"subject\":\"person\",\"frame\":\"full\",\"max\":5}");
        with(json, "/effects/3/form/-", "{\"type\":\"switch\",\"key\":\"photoAgreed\",\"label\":\"The person in the photo agreed\",\"optional\":false}");
        return with(json, "/effects/3/form/-", "{\"type\":\"switch\",\"key\":\"clipAgreed\",\"label\":\"The person in the video agreed\",\"optional\":false}");
    }

    /** Everything that came later: a season, countries, seconds for each option, music under a dance, and no video of a picture. */
    static ObjectNode withAll () {
        ObjectNode json = with(json(), "/models/1/clipField", "\"video_url\"");
        with(json, "/effects/3/sound", "\"music\"");
        with(json, "/effects/3/recipe/steps/0/clip", "\"ref/dance\"");
        with(json, "/effects/3/recipe/music", "\"ref/music/beat\"");
        with(json, "/effects/3/form/1/options/0/seconds", "5");
        with(json, "/effects/3/form/1/options/1/seconds", "5");
        ObjectNode snow = json.at("/effects/1").deepCopy();
        snow.put("id", "snow").put("title", "Snow").put("still", true).put("season", "winter");
        json.withArray("effects").add(snow);
        with(json, "/home/seasons", """
                [{"id":"winter","name":"Winter","windows":[{"from":"2027-01-20T00:00","to":"2027-03-01T00:00"},
                 {"from":"2027-06-01T00:00","to":"2027-08-01T00:00","countries":["AU","NZ"]}]}]""");
        with(json, "/campaigns/0/ready", "true");
        with(json, "/campaigns/0/notIn", "[\"AU\",\"NZ\"]");
        return with(json, "/campaigns/0/sections/0/data/items/-", "\"snow\"");
    }

    /** Sets the value at a path such as /effects/0/credits. The value is JSON, "null" removes it, and a last part of "-" adds to a list. */
    static ObjectNode with (ObjectNode content, String path, String value) {
        try {
            int cut = path.lastIndexOf('/');
            JsonNode parent = content.at(path.substring(0, cut));
            String name = path.substring(cut + 1);
            JsonNode node = JSON.readTree(value);
            if (parent instanceof ArrayNode list) {
                if (name.equals("-")) {
                    list.add(node);
                } else if (node.isNull()) {
                    list.remove(Integer.parseInt(name));
                } else {
                    list.set(Integer.parseInt(name), node);
                }
            } else if (node.isNull()) {
                ((ObjectNode) parent).remove(name);
            } else {
                ((ObjectNode) parent).set(name, node);
            }
            return content;
        } catch (IOException e) {
            throw new IllegalArgumentException(path + " " + value, e);
        }
    }

    static Content content (ObjectNode json) {
        Map<String, Effect> effects = map(json, "effects", Effect.class, Effect::getId);
        Map<String, MediaAsset> media = new LinkedHashMap<>();
        effects.keySet().forEach(id -> List.of("poster", "large", "loop", "full", "before").forEach(name -> add(media, "fx/" + id + "/" + name)));
        add(media, "looks/party");
        add(media, "ref/dance");
        add(media, "ref/music/beat");
        return new Content(effects, map(json, "models", AiModel.class, AiModel::getId), ContentJson.convert(json.get("home"), HomeLayout.class, "home"),
                map(json, "campaigns", Campaign.class, Campaign::getId), ContentJson.convert(json.get("store"), StorePage.class, "store"), media,
                Map.of("p1", 140, "p2", 5200)).withReadyModels();
    }

    private static void add (Map<String, MediaAsset> media, String name) {
        boolean video = name.endsWith("loop") || name.endsWith("full") || name.startsWith("ref");
        media.put(name, new MediaAsset().setId(name).setKey("media/" + name + "-x" + (video ? ".mp4" : ".webp"))
                .setType(video ? MediaProbe.MP4 : MediaProbe.WEBP).setWidth(450).setHeight(800).setHidden(name.startsWith("ref")));
    }

    private static <T> Map<String, T> map (ObjectNode json, String name, Class<T> type, Function<T, String> id) {
        Map<String, T> records = new LinkedHashMap<>();
        json.get(name).forEach(node -> {
            T record = ContentJson.convert(node, type, name);
            records.put(id.apply(record), record);
        });
        return records;
    }
}
