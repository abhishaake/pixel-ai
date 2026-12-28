package com.av.pixel.safety;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Type, size and direction of a picture from its first bytes, before anything is unpacked. */
record ImageHeader (String type, int width, int height, int direction) {

    static final String JPEG = "image/jpeg";
    static final String PNG = "image/png";
    static final String WEBP = "image/webp";

    private static final int UPRIGHT = 1;
    private static final int DIRECTION_TAG = 0x0112;
    /** A real photo has about ten. Each one goes over the whole picture, so many in a small file keep a server busy. */
    static final int MOST_SCANS = 15;
    /** Scans times pixels. An ordinary photo of 50 megapixels has this. */
    static final long MOST_WORK = 500_000_000;

    /** @return null when it is none of the three types or broken */
    static ImageHeader of (byte[] file) {
        try {
            ByteBuffer f = ByteBuffer.wrap(file);
            ImageHeader found = null;
            if (file.length > 30 && (f.getInt(0) >>> 8) == 0xffd8ff) {
                found = jpeg(f);
            } else if (file.length > 30 && f.getLong(0) == 0x89504e470d0a1a0aL && f.getInt(12) == 0x49484452) {
                found = png(f);
            } else if (file.length > 30 && word(file, 0).equals("RIFF") && word(file, 8).equals("WEBP")) {
                found = webp(f.order(ByteOrder.LITTLE_ENDIAN));
            }
            return found != null && found.width > 0 && found.height > 0 ? found : null;
        } catch (IndexOutOfBoundsException | BufferUnderflowException | IllegalArgumentException e) {
            return null;
        }
    }

    boolean isTooLarge () {
        return width > ImageReader.MAX_EDGE || height > ImageReader.MAX_EDGE || (long) width * height > ImageReader.MAX_PIXELS;
    }

    boolean isSideways () {
        return direction >= 5;
    }

    private static ImageHeader jpeg (ByteBuffer f) {
        int direction = UPRIGHT;
        for (int at = 2; ; ) {
            if (u8(f, at) != 0xff) {
                return null;
            }
            int marker = u8(f, at + 1);
            if (marker == 0xff) {
                at++;
                continue;
            }
            int length = u16(f, at + 2);
            if (length < 2) {
                return null;
            }
            // SOF0 to SOF15 without the tables that share their range
            if (marker >= 0xc0 && marker <= 0xcf && marker != 0xc4 && marker != 0xc8 && marker != 0xcc) {
                ImageHeader header = new ImageHeader(JPEG, u16(f, at + 7), u16(f, at + 5), direction);
                int scans = scans(f, at);
                return scans > MOST_SCANS || (long) scans * header.width * header.height > MOST_WORK ? null : header;
            }
            if (marker == 0xe1 && length > 16 && f.getInt(at + 4) == 0x45786966) {
                direction = direction(f, at + 10, at + 2 + length);
            }
            at += 2 + length;
        }
    }

    /**
     * What a phone puts behind the end, like a small video, does not count, and details and comments are skipped. Java and
     * ffmpeg do not agree on where other parts end, so whatever looks like a scan inside of them counts too.
     *
     * @param size where the size of the picture stands. An end before it is none
     */
    private static int scans (ByteBuffer f, int size) {
        int scans = 0;
        int partEnd = 0;
        for (int at = 2; at + 3 < f.limit(); at++) {
            int marker = f.get(at) == (byte) 0xff ? u8(f, at + 1) : 0;
            // Not a mark, or one without a length
            if (marker <= 0x01 || marker == 0xff || marker >= 0xd0 && marker <= 0xd8) {
                continue;
            }
            boolean isInside = at < partEnd;
            if (marker == 0xd9) {
                if (!isInside && at > size) {
                    break;
                }
                continue;
            }
            if (marker == 0xda) {
                scans++;
            }
            int next = at + 2 + Math.max(2, u16(f, at + 2));
            boolean isText = marker >= 0xe0 && marker <= 0xef || marker == 0xfe;
            if (!isText) {
                partEnd = Math.max(partEnd, next);
            } else if (!isInside && next <= f.limit()) {
                at = next - 1;
            }
        }
        return scans;
    }

    private static ImageHeader png (ByteBuffer f) {
        int direction = UPRIGHT;
        for (long at = 8; at + 12 <= f.limit(); ) {
            int length = f.getInt((int) at);
            int name = f.getInt((int) at + 4);
            if (length < 0 || name == 0x49454e44) {
                break;
            }
            if (name == 0x65584966 && at + 8 + length <= f.limit()) {
                direction = direction(f, (int) at + 8, (int) at + 8 + length);
            }
            at += 12L + length;
        }
        return new ImageHeader(PNG, f.getInt(16), f.getInt(20), direction);
    }

    private static ImageHeader webp (ByteBuffer f) {
        return switch (word(f.array(), 12)) {
            case "VP8 " -> new ImageHeader(WEBP, u16(f, 26) & 0x3fff, u16(f, 28) & 0x3fff, UPRIGHT);
            case "VP8L" -> new ImageHeader(WEBP, (f.getInt(21) & 0x3fff) + 1, (f.getInt(21) >>> 14 & 0x3fff) + 1, UPRIGHT);
            case "VP8X" -> new ImageHeader(WEBP, (f.getInt(23) >>> 8) + 1, (f.getInt(26) >>> 8) + 1, webpDirection(f));
            default -> null;
        };
    }

    private static int webpDirection (ByteBuffer f) {
        for (long at = 12; at + 8 <= f.limit(); ) {
            long length = Integer.toUnsignedLong(f.getInt((int) at + 4));
            if (word(f.array(), (int) at).equals("EXIF") && at + 8 + length <= f.limit() && length > 14) {
                int from = (int) at + 8;
                boolean named = word(f.array(), from).equals("Exif");
                return direction(f, named ? from + 6 : from, from + (int) length);
            }
            at += 8 + length + (length & 1);
        }
        return UPRIGHT;
    }

    /** Reads one number out of the camera details. Anything strange means upright. */
    private static int direction (ByteBuffer file, int from, int to) {
        try {
            ByteBuffer f = ByteBuffer.wrap(file.array(), from, to - from).slice();
            f.order(f.getShort(0) == 0x4949 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
            int list = f.getInt(4);
            int count = u16(f, list);
            for (int i = 0; i < count; i++) {
                int at = list + 2 + 12 * i;
                if (u16(f, at) == DIRECTION_TAG) {
                    int direction = u16(f, at + 8);
                    return direction >= 1 && direction <= 8 ? direction : UPRIGHT;
                }
            }
        } catch (IndexOutOfBoundsException | IllegalArgumentException e) {
            return UPRIGHT;
        }
        return UPRIGHT;
    }

    private static int u8 (ByteBuffer f, int at) {
        return f.get(at) & 0xff;
    }

    private static int u16 (ByteBuffer f, int at) {
        return f.getShort(at) & 0xffff;
    }

    private static String word (byte[] file, int at) {
        return new String(file, at, 4, StandardCharsets.US_ASCII);
    }
}
