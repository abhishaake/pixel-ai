package com.av.pixel.files;

import org.apache.commons.lang3.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

/** A folder on this computer, for development. Its links lead to our own FileController. */
public class FolderFiles implements PrivateFiles {

    public static final String READ = "GET";
    public static final String WRITE = "PUT";

    private static final int SHORTEST_KEY = 32;
    private static final String UNKNOWN_TYPE = "application/octet-stream";

    /** What a link allows. */
    public record Permit (String key, String type, int bytes) {
    }

    private final Path root;
    private final String address;
    private final byte[] linkKey;
    private final Clock clock;

    FolderFiles (Path root, String publicUrl, String linkKey, Clock clock) {
        this.root = root.toAbsolutePath().normalize();
        this.address = StringUtils.removeEnd(publicUrl, "/") + "/api/v2/files/";
        this.linkKey = StringUtils.isBlank(linkKey) ? random() : linkKey.getBytes(StandardCharsets.UTF_8);
        if (this.linkKey.length < SHORTEST_KEY) {
            throw new IllegalArgumentException("files.link-key needs at least " + SHORTEST_KEY + " characters");
        }
        this.clock = clock;
    }

    @Override
    public void put (String key, byte[] body, String type) {
        try {
            Path file = inside(FileKeys.ofUser(key));
            Files.createDirectories(file.getParent());
            Path unfinished = Files.createTempFile(file.getParent(), ".new", null);
            try {
                Files.write(unfinished, body);
                Files.move(unfinished, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(unfinished);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public byte[] get (String key) {
        try {
            Path file = inside(FileKeys.safe(key));
            return Files.isRegularFile(file) ? Files.readAllBytes(file) : null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void delete (String key) {
        try {
            Files.deleteIfExists(inside(FileKeys.ofUser(key)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public String link (String key, Duration lasts) {
        return address + token(READ, FileKeys.safe(key), type(key), 0, lasts);
    }

    /** The AI company cannot reach this computer, so it gets the file itself. */
    @Override
    public String forEngine (String key, String type, Duration lasts) {
        byte[] body = get(key);
        if (body == null) {
            throw new IllegalStateException("The file for the AI company is missing");
        }
        return "data:" + type + ";base64," + Base64.getEncoder().encodeToString(body);
    }

    @Override
    public Upload upload (String key, String type, int bytes, Duration lasts) {
        return new Upload(address + token(WRITE, FileKeys.ofUser(key), type, bytes, lasts), Map.of("Content-Type", type));
    }

    /** @return what the token allows, or null when it is not ours, too old or meant for something else */
    public Permit permit (String token, String method) {
        try {
            String[] parts = token.split("\\.", -1);
            if (parts.length != 2 || !MessageDigest.isEqual(sign(parts[0]), Base64.getUrlDecoder().decode(parts[1]))) {
                return null;
            }
            String[] says = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8).split("\n", -1);
            if (!says[0].equals(method) || Long.parseLong(says[4]) <= clock.millis()) {
                return null;
            }
            return new Permit(says[1], says[2], Integer.parseInt(says[3]));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private String token (String method, String key, String type, int bytes, Duration lasts) {
        String says = String.join("\n", method, key, type, String.valueOf(bytes), String.valueOf(clock.millis() + lasts.toMillis()));
        String text = encode(says.getBytes(StandardCharsets.UTF_8));
        return text + "." + encode(sign(text));
    }

    private byte[] sign (String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(linkKey, "HmacSHA256"));
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private Path inside (String key) {
        Path file = root.resolve(key).normalize();
        if (!file.startsWith(root)) {
            throw new IllegalArgumentException("Not inside the folder");
        }
        return file;
    }

    private static String encode (byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] random () {
        byte[] key = new byte[SHORTEST_KEY];
        new SecureRandom().nextBytes(key);
        return key;
    }

    private static String type (String key) {
        return switch (key.substring(key.lastIndexOf('.') + 1)) {
            case "jpg" -> "image/jpeg";
            case "png" -> "image/png";
            case "webp" -> "image/webp";
            case "mp4" -> "video/mp4";
            default -> UNKNOWN_TYPE;
        };
    }
}
