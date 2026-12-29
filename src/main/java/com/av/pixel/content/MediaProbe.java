package com.av.pixel.content;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Reads type and size from the file itself, because a name or header can be wrong. */
record MediaProbe (String type, int width, int height, Integer millis, boolean startsAtOnce) {

    static final String WEBP = "image/webp";
    static final String MP4 = "video/mp4";

    /** @return null when it is neither a WebP picture nor an MP4 video */
    static MediaProbe of (byte[] file) {
        try {
            if (file.length > 30 && word(file, 0).equals("RIFF") && word(file, 8).equals("WEBP")) {
                return webp(file);
            }
            if (file.length > 30 && word(file, 4).equals("ftyp")) {
                return mp4(file);
            }
        } catch (IndexOutOfBoundsException | IllegalArgumentException e) {
            return null;
        }
        return null;
    }

    /** Whether an MP4 has a track with sound that is not empty. */
    static boolean hasSound (byte[] file) {
        try {
            int[] moov = box(file, 0, file.length, "moov");
            int[] trak = moov == null ? null : box(file, moov[0], moov[1], "trak");
            for (; trak != null; trak = box(file, trak[1], moov[1], "trak")) {
                int[] hdlr = inside(file, trak, "mdia", "hdlr");
                int[] sizes = inside(file, trak, "mdia", "minf", "stbl", "stsz");
                if (hdlr != null && sizes != null && word(file, hdlr[0] + 8).equals("soun") && ByteBuffer.wrap(file).getInt(sizes[0] + 8) != 0) {
                    return true;
                }
            }
            return false;
        } catch (IndexOutOfBoundsException | IllegalArgumentException e) {
            return false;
        }
    }

    private static int[] inside (byte[] file, int[] box, String... names) {
        int[] now = box;
        for (String name : names) {
            now = now == null ? null : box(file, now[0], now[1], name);
        }
        return now;
    }

    private static MediaProbe webp (byte[] f) {
        int width;
        int height;
        switch (word(f, 12)) {
            case "VP8 " -> {
                width = (b(f, 26) | b(f, 27) << 8) & 0x3fff;
                height = (b(f, 28) | b(f, 29) << 8) & 0x3fff;
            }
            case "VP8L" -> {
                int bits = b(f, 21) | b(f, 22) << 8 | b(f, 23) << 16 | b(f, 24) << 24;
                width = (bits & 0x3fff) + 1;
                height = (bits >>> 14 & 0x3fff) + 1;
            }
            case "VP8X" -> {
                width = (b(f, 24) | b(f, 25) << 8 | b(f, 26) << 16) + 1;
                height = (b(f, 27) | b(f, 28) << 8 | b(f, 29) << 16) + 1;
            }
            default -> {
                return null;
            }
        }
        return width > 0 && height > 0 ? new MediaProbe(WEBP, width, height, null, true) : null;
    }

    private static MediaProbe mp4 (byte[] file) {
        int[] moov = box(file, 0, file.length, "moov");
        int[] mdat = box(file, 0, file.length, "mdat");
        if (moov == null || mdat == null) {
            return null;
        }
        int[] mvhd = box(file, moov[0], moov[1], "mvhd");
        if (mvhd == null) {
            return null;
        }
        ByteBuffer buffer = ByteBuffer.wrap(file);
        boolean longTimes = file[mvhd[0]] == 1;
        long scale = Integer.toUnsignedLong(buffer.getInt(mvhd[0] + (longTimes ? 20 : 12)));
        long length = longTimes ? buffer.getLong(mvhd[0] + 24) : Integer.toUnsignedLong(buffer.getInt(mvhd[0] + 16));
        for (int from = moov[0]; ; ) {
            int[] trak = box(file, from, moov[1], "trak");
            if (trak == null || scale == 0) {
                return null;
            }
            int[] tkhd = box(file, trak[0], trak[1], "tkhd");
            int width = tkhd == null ? 0 : buffer.getInt(tkhd[1] - 8) >>> 16;
            int height = tkhd == null ? 0 : buffer.getInt(tkhd[1] - 4) >>> 16;
            if (width > 0 && height > 0) {
                return new MediaProbe(MP4, width, height, (int) (1000 * length / scale), moov[0] < mdat[0]);
            }
            from = trak[1];
        }
    }

    /** @return start and end of the inside of the first box with this name */
    private static int[] box (byte[] file, int from, int to, String name) {
        ByteBuffer buffer = ByteBuffer.wrap(file);
        for (long at = from; at + 8 <= to; ) {
            long size = Integer.toUnsignedLong(buffer.getInt((int) at));
            int head = 8;
            if (size == 1) {
                size = buffer.getLong((int) at + 8);
                head = 16;
            } else if (size == 0) {
                size = to - at;
            }
            if (size < head || at + size > to) {
                return null;
            }
            if (word(file, (int) at + 4).equals(name)) {
                return new int[]{(int) at + head, (int) (at + size)};
            }
            at += size;
        }
        return null;
    }

    private static String word (byte[] file, int at) {
        return new String(file, at, 4, StandardCharsets.ISO_8859_1);
    }

    private static int b (byte[] file, int at) {
        return file[at] & 0xff;
    }
}
