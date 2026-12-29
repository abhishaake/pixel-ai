package com.av.pixel.content;

import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.exception.Error;
import com.av.pixel.files.PrivateFiles;
import lombok.AllArgsConstructor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Takes finished pictures and clips. It refuses what would make the app slow. */
@Service
@AllArgsConstructor
public class MediaService {

    /** Files whose name starts with this are only for our server. */
    private static final String PRIVATE = "ref/";
    private static final String MUSIC = "ref/music/";

    private static final Pattern NAME = Pattern.compile("[a-z0-9-]{1,40}(/[a-z0-9-]{1,40}){1,3}");
    private static final String KEY = "/[a-z0-9-]{1,40}(/[a-z0-9-]{1,60}){1,3}\\.(webp|mp4)";
    private static final Pattern PUBLIC_KEY = Pattern.compile("media" + KEY);
    private static final Pattern PRIVATE_KEY = Pattern.compile("private" + KEY);
    private static final Pattern BLUR = Pattern.compile("[0-9A-Za-z#$%*+,\\-.:;=?@\\[\\]^_{|}~]{6,60}");
    static final int KB = 1024;
    private static final int LONGEST_LOOP_MS = 3_600;

    /** The files that show an effect. Their names are fx/ID/ and one of these. */
    static final List<String> SAMPLES = List.of("poster", "large", "loop", "full", "before");
    static final Map<String, Integer> LARGEST = Map.of("poster", 80 * KB, "before", 80 * KB, "large", 400 * KB,
            "loop", 350 * KB, "full", 3_000 * KB);
    static final int LARGEST_OTHER = 250 * KB;
    public static final int LARGEST_PRIVATE = 10_000 * KB;

    private final ContentConfig config;
    private final MongoTemplate mongoTemplate;
    private final AdminLog adminLog;
    private final PrivateFiles files;

    public MediaAsset save (String name, byte[] body, String blur, Integer focus) {
        return write(store(name, body, blur, focus));
    }

    /** Puts only the file into the storage. Nothing uses it before {@link #write}. @return its record */
    MediaAsset store (String name, byte[] body, String blur, Integer focus) {
        checkName(name);
        boolean hidden = name.startsWith(PRIVATE);
        MediaProbe probe = body == null ? null : MediaProbe.of(body);
        require(probe != null, "It must be a WebP picture or an MP4 video");
        int limit = hidden ? LARGEST_PRIVATE : LARGEST.getOrDefault(name.substring(name.lastIndexOf('/') + 1), LARGEST_OTHER);
        require(body.length <= limit, name + " has " + body.length / KB + " KB, the most is " + limit / KB + " KB");
        require(hidden || probe.startsAtOnce(), name + " must be saved for fast start, or it only plays after it is loaded completely");
        require(!name.endsWith("/loop") || probe.millis() != null && probe.millis() <= LONGEST_LOOP_MS, name + " is longer than 3 seconds");
        require(hidden || !MediaProbe.WEBP.equals(probe.type()) || blur != null && BLUR.matcher(blur).matches(), name + " needs its blurred version");
        require(focus == null || focus >= 0 && focus <= 100, "focus must be 0 to 100");
        require(!name.startsWith(MUSIC) || MediaProbe.hasSound(body), "This file has no sound. Music must be an MP4 with sound");

        String key = (hidden ? "private/" : "media/") + name + "-" + ContentJson.hash(body)
                + (MediaProbe.WEBP.equals(probe.type()) ? ".webp" : ".mp4");
        if (hidden) {
            config.store().putPrivate(key, body, probe.type());
        } else {
            config.store().put(key, body, probe.type(), true);
        }
        return new MediaAsset().setId(name).setKey(key).setType(probe.type()).setBytes(body.length)
                .setWidth(probe.width()).setHeight(probe.height()).setMillis(probe.millis()).setBlur(blur).setFocus(focus)
                .setHidden(hidden).setUpdated(new Date());
    }

    /** From now on the drafts have this file. */
    MediaAsset write (MediaAsset asset) {
        MediaAsset saved = mongoTemplate.save(asset);
        adminLog.write("upload", asset.getKey());
        return saved;
    }

    /** @param focus how far down the important part is, in percent */
    public MediaAsset focus (String name, Integer focus) {
        require(focus != null && focus >= 0 && focus <= 100, "focus must be 0 to 100");
        MediaAsset asset = name == null ? null : mongoTemplate.findAndModify(
                Query.query(Criteria.where("_id").is(name).and("type").is(MediaProbe.WEBP).and("hidden").ne(true)),
                new Update().set("focus", focus).set("updated", new Date()), FindAndModifyOptions.options().returnNew(true), MediaAsset.class);
        if (asset == null) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no picture " + name);
        }
        adminLog.write("focus", name + " " + focus);
        return asset;
    }

    /** Takes a file away from an effect. Versions that use it keep it, because the file itself stays. */
    void forget (String name) {
        if (mongoTemplate.remove(Query.query(Criteria.where("_id").is(name)), MediaAsset.class).getDeletedCount() > 0) {
            adminLog.write("remove media", name);
        }
    }

    /** @param type of the file, for the browser */
    public record Stored (byte[] body, String type) {
    }

    /**
     * A picture or clip for the admin page. Files of users are never given out here, whatever is asked.
     *
     * @return null when there is no such file
     */
    public Stored read (String key) {
        if (key == null) {
            return null;
        }
        if (PUBLIC_KEY.matcher(key).matches()) {
            byte[] body = config.store().get(key);
            return body == null ? null : new Stored(body, key.endsWith(".webp") ? MediaProbe.WEBP : MediaProbe.MP4);
        }
        if (!PRIVATE_KEY.matcher(key).matches()) {
            return null;
        }
        MediaAsset asset = mongoTemplate.findOne(Query.query(Criteria.where("key").is(key).and("hidden").is(true)), MediaAsset.class);
        byte[] body = asset == null ? null : files.get(key);
        return body == null ? null : new Stored(body, asset.getType());
    }

    static void checkName (String name) {
        require(name != null && NAME.matcher(name).matches(), "The name must look like fx/family-hug/poster");
    }

    private static void require (boolean fine, String message) {
        if (!fine) {
            throw new Error(HttpStatus.BAD_REQUEST, message);
        }
    }
}
