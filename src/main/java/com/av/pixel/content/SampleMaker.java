package com.av.pixel.content;

import com.av.pixel.content.draft.Effect;
import com.av.pixel.content.draft.MediaAsset;
import com.av.pixel.exception.Error;
import com.av.pixel.exception.Refusal;
import com.av.pixel.safety.Busy;
import com.av.pixel.safety.Ffmpeg;
import com.av.pixel.safety.Ffmpeg.Folder;
import com.av.pixel.safety.ImageReader;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.AllArgsConstructor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import javax.imageio.ImageIO;

/**
 * Makes the small, fast files of the app from one picture or video, so that the owner needs no program for it. The
 * numbers are those of docs/ios-revamp/content/make_media.py, which made the first samples.
 */
@Service
@AllArgsConstructor
public class SampleMaker {

    private static final String PICTURES = "pic/";
    /** Every name part of a media file has at most this many letters, see MediaService */
    private static final int LONGEST_ID = 40;

    private static final int CARD = 450, PAGE = 1080, LOOP = 432, FULL = 720;
    private static final int BEST_PICTURE = 78, WORST_PICTURE = 45, PICTURE_STEP = 6;
    private static final int LOOP_QUALITY = 30, FULL_QUALITY = 25, WORST_VIDEO = 41, VIDEO_STEP = 2;
    private static final double LOOP_SECONDS = 3, LONGEST_SECONDS = 60.5;
    /** The last picture is looked for from here. Farther back when the end holds only sound */
    private static final double[] BEFORE_END = {0.5, 3};

    /** QuickTime and MP4. One name for both in ffmpeg */
    private static final String MOV = "mov";
    private static final Set<String> VIDEO_BOXES = Set.of("ftyp", "moov", "mdat", "wide", "free", "skip");
    /** Pictures in the same kind of container, such as HEIC of an iPhone */
    private static final Set<String> PICTURE_BRANDS = Set.of("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1", "avif", "avis");
    private static final Set<String> OLD_COLOURS = Set.of("smpte170m", "bt470bg");
    private static final String HDR = "bt2020";
    /** What a new iPhone films in, turned into ordinary colours. Its light curve is close enough to that of ordinary video */
    private static final String FROM_HDR = ",colorspace=all=bt709:iall=bt2020:itrc=bt2020-10";

    /** Written into the file, or a phone has to guess */
    private static final String USUAL_COLOURS = ",format=yuv420p,setparams=range=tv:color_primaries=bt709:color_trc=bt709:colorspace=bt709";

    private static final String UNREADABLE = "We can't read this file. Save the picture as JPEG or PNG, or the video as MP4.";

    private final ContentConfig config;
    private final Ffmpeg ffmpeg;
    private final ImageReader images;
    private final MediaService media;
    private final MongoTemplate mongoTemplate;

    /** Videos keep a whole processor busy, and only one person uses this. */
    private final Semaphore room = new Semaphore(1);

    /**
     * @param media   the new records by name. Null for one that was removed
     * @param seconds length of a video, null for a picture
     */
    public record Sample (Map<String, MediaAsset> media, String kind, Integer seconds, boolean sound) {
    }

    /** @param blur null for a video */
    private record Made (byte[] body, String blur) {
    }

    private record Video (double seconds, boolean sound, String colours, boolean hdr) {
    }

    /**
     * What the effect makes: a picture or a video.
     *
     * @param fromEnd the card clip and the still picture show the end of the video, because that explains the effect better
     */
    public Sample result (String effect, InputStream body, boolean fromEnd) throws IOException {
        return result(effect, body, fromEnd, null);
    }

    /** @param photo also becomes the picture from before, or null. When one of the two cannot be used, both stay as they were */
    public Sample result (String effect, InputStream body, boolean fromEnd, byte[] photo) throws IOException {
        return work(effect, body, (in, folder) -> {
            Map<String, Made> made = new LinkedHashMap<>();
            if (photo != null) {
                made.put("before", before(Files.write(folder.file("photo"), photo), folder));
            }
            if (!isVideo(in)) {
                still(made, clean(in, folder), folder);
                Map<String, MediaAsset> saved = save(effect, made);
                // Or the app would go on playing the old clip
                for (String old : List.of("loop", "full")) {
                    media.forget(name(effect, old));
                    saved.put(name(effect, old), null);
                }
                return new Sample(saved, "image", null, false);
            }
            Video video = measure(in, folder);
            still(made, frame(in, folder, video, fromEnd), folder);
            made.put("loop", new Made(clip(in, folder, video, "loop", fromEnd), null));
            made.put("full", new Made(clip(in, folder, video, "full", false), null));
            return new Sample(save(effect, made), "video", (int) Math.max(1, Math.round(video.seconds())), video.sound());
        });
    }

    /** The photo that the effect began with. */
    public Sample before (String effect, InputStream body) throws IOException {
        return work(effect, body, (in, folder) -> {
            return new Sample(save(effect, Map.of("before", before(in, folder))), "image", null, false);
        });
    }

    private Made before (Path in, Folder folder) throws IOException {
        if (isVideo(in)) {
            throw refused("The picture from before must be a photo, not a video.");
        }
        Path photo = clean(in, folder);
        return new Made(webp(photo, folder, "before", CARD), blur(photo));
    }

    /** For banners, style cards and headers of festivals. */
    public MediaAsset picture (String name, InputStream body) throws IOException {
        if (name == null || !name.startsWith(PICTURES)) {
            throw new Error(HttpStatus.BAD_REQUEST, "The name must begin with " + PICTURES);
        }
        MediaService.checkName(name);
        return inFolder(body, (in, folder) -> {
            Path picture = clean(in, folder);
            return media.save(name, webp(picture, folder, "picture", PAGE), blur(picture), null);
        });
    }

    private interface Work<T> {
        T with (Path in, Folder folder) throws IOException;
    }

    private Sample work (String effect, InputStream body, Work<Sample> work) throws IOException {
        if (!mongoTemplate.exists(Query.query(Criteria.where("_id").is(effect)), Effect.class)) {
            throw new Error(HttpStatus.NOT_FOUND, "There is no effect " + effect);
        }
        if (effect.length() > LONGEST_ID) {
            throw new Error(HttpStatus.BAD_REQUEST, "The id of this effect is too long for its files. Copy the effect and choose a shorter one");
        }
        return inFolder(body, (in, folder) -> {
            // Asked after the upload, or the browser would only see a broken connection
            if (!room.tryAcquire()) {
                throw later("Another sample is being made right now. Please try again in a moment.");
            }
            try {
                return work.with(in, folder);
            } finally {
                room.release();
            }
        });
    }

    private <T> T inFolder (InputStream body, Work<T> work) throws IOException {
        config.store();
        if (!ffmpeg.isThere()) {
            throw later("This server cannot work with pictures and videos right now, because ffmpeg is missing.");
        }
        try (Folder folder = ffmpeg.folder()) {
            Path in = folder.file("in");
            Files.copy(body, in);
            return work.with(in, folder);
        } catch (Busy e) {
            throw later("This took too long, or the server is busy. Please try again, or use a shorter or smaller video.");
        }
    }

    /** All files first. When the storage fails half way, the drafts still have the old sample, and not a mix of both. */
    private Map<String, MediaAsset> save (String effect, Map<String, Made> made) {
        List<MediaAsset> stored = new ArrayList<>();
        made.forEach((file, one) -> stored.add(media.store(name(effect, file), one.body(), one.blur(), null)));
        Map<String, MediaAsset> saved = new LinkedHashMap<>();
        stored.forEach(asset -> saved.put(asset.getId(), media.write(asset)));
        return saved;
    }

    private static String name (String effect, String file) {
        return "fx/" + effect + "/" + file;
    }

    private static boolean isVideo (Path file) throws IOException {
        byte[] start;
        try (InputStream in = Files.newInputStream(file)) {
            start = in.readNBytes(12);
        }
        return start.length == 12 && VIDEO_BOXES.contains(new String(start, 4, 4, StandardCharsets.ISO_8859_1))
                && !PICTURE_BRANDS.contains(new String(start, 8, 4, StandardCharsets.ISO_8859_1));
    }

    /** Upright, without the place and never too large. */
    private Path clean (Path in, Folder folder) throws IOException {
        try {
            return Files.write(folder.file("clean.jpg"), images.read(Files.readAllBytes(in)).jpeg());
        } catch (ImageReader.Unreadable e) {
            throw refused(UNREADABLE);
        }
    }

    private void still (Map<String, Made> made, Path picture, Folder folder) throws IOException {
        String blur = blur(picture);
        made.put("poster", new Made(webp(picture, folder, "poster", CARD), blur));
        made.put("large", new Made(webp(picture, folder, "large", PAGE), blur));
    }

    private static String blur (Path picture) throws IOException {
        BufferedImage image = ImageIO.read(picture.toFile());
        if (image == null) {
            throw refused(UNREADABLE);
        }
        return BlurHash.of(image);
    }

    private byte[] webp (Path picture, Folder folder, String file, int width) throws IOException {
        Path out = folder.file(file + ".webp");
        String format = picture.toString().endsWith(".png") ? "png_pipe" : "jpeg_pipe";
        for (int quality = BEST_PICTURE; ; quality -= PICTURE_STEP) {
            must(ffmpeg.convert(picture, format, List.of("-frames:v", "1", "-vf", "scale='min(" + width + ",iw)':-1:flags=lanczos", "-pix_fmt", "bgra",
                    "-map_metadata", "-1", "-c:v", "libwebp", "-quality", String.valueOf(quality), "-compression_level", "6", "-threads", "1", "-f", "webp", out.toString())));
            if (Files.size(out) <= limit(file)) {
                return Files.readAllBytes(out);
            }
            if (quality < WORST_PICTURE) {
                throw refused("This picture has too many small details. Please use another one.");
            }
        }
    }

    private byte[] clip (Path in, Folder folder, Video video, String file, boolean fromEnd) throws IOException {
        boolean loop = "loop".equals(file);
        Path out = folder.file(file + ".mp4");
        double from = loop && fromEnd ? Math.max(0, video.seconds() - LOOP_SECONDS - 0.02) : 0;
        for (int quality = loop ? LOOP_QUALITY : FULL_QUALITY; quality <= WORST_VIDEO; ) {
            List<String> output = new ArrayList<>(List.of("-map", "0:v:0"));
            if (loop) {
                output.addAll(List.of("-t", String.valueOf(LOOP_SECONDS)));
            } else if (video.sound()) {
                output.addAll(List.of("-map", "0:a:0", "-c:a", "aac", "-b:a", "96k", "-ac", "2"));
            }
            output.addAll(List.of("-vf", size(loop ? LOOP : FULL, video) + USUAL_COLOURS, "-fpsmax", "30", "-c:v", "libx264", "-preset", "fast",
                    "-threads", "1", "-crf", String.valueOf(quality), "-map_metadata", "-1", "-map_chapters", "-1", "-movflags", "+faststart", "-f", "mp4", out.toString()));
            must(ffmpeg.convert(in, MOV, from, output));
            double tooLarge = (double) Files.size(out) / limit(file);
            if (tooLarge <= 1) {
                return Files.readAllBytes(out);
            }
            // Half the size needs three steps. Those that surely do not help are left out
            quality += VIDEO_STEP * Math.max(1, (int) (2.5 * Math.log(tooLarge) / Math.log(2)));
        }
        throw refused("This video is too long or has too much movement. Please use a shorter one.");
    }

    /** Even numbers, because the format needs them. Never larger than it was. */
    private static String size (int width, Video video) {
        return "scale='trunc(min(" + width + ",iw)/2)*2':-2:flags=lanczos"
                + (video.hdr() ? FROM_HDR : ":in_color_matrix=" + video.colours() + ":out_color_matrix=bt709:out_range=tv");
    }

    private Path frame (Path in, Folder folder, Video video, boolean fromEnd) {
        Path out = folder.file("frame.png");
        String filter = size(PAGE, video) + ",scale=in_color_matrix=bt709,format=rgb24";
        if (!fromEnd) {
            must(ffmpeg.convert(in, MOV, List.of("-map", "0:v:0", "-frames:v", "1", "-vf", filter, "-threads", "1", "-f", "image2", out.toString())));
        }
        for (double before : BEFORE_END) {
            if (fromEnd && !Files.exists(out)) {
                // Each picture replaces the one before, so the last one stays
                must(ffmpeg.convert(in, MOV, Math.max(0, video.seconds() - before),
                        List.of("-map", "0:v:0", "-vf", filter, "-threads", "1", "-f", "image2", "-update", "1", out.toString())));
            }
        }
        must(Files.exists(out));
        return out;
    }

    private Video measure (Path in, Folder folder) throws IOException {
        String answer = ffmpeg.probe(in, MOV, folder.file("probe.json"));
        must(answer != null);
        JsonNode probe = ContentJson.read(answer);
        JsonNode stream = probe.at("/streams/0");
        double seconds = stream.path("duration").asDouble(probe.at("/format/duration").asDouble());
        must(seconds > 0 && stream.path("width").asInt() > 1 && stream.path("height").asInt() > 1);
        if (seconds > LONGEST_SECONDS) {
            throw refused("This video is longer than 60 seconds. Please use a shorter one.");
        }
        return new Video(seconds, ffmpeg.hasSound(in, MOV, folder.file("sound.json")),
                OLD_COLOURS.contains(stream.path("color_space").asText()) ? "bt601" : "bt709", HDR.equals(stream.path("color_primaries").asText()));
    }

    private static int limit (String file) {
        return MediaService.LARGEST.getOrDefault(file, MediaService.LARGEST_OTHER);
    }

    private static void must (boolean readable) {
        if (!readable) {
            throw refused(UNREADABLE);
        }
    }

    private static Error refused (String text) {
        return new Error(HttpStatus.UNPROCESSABLE_ENTITY, text);
    }

    private static Refusal later (String text) {
        return new Refusal(HttpStatus.SERVICE_UNAVAILABLE, "later", text);
    }
}
