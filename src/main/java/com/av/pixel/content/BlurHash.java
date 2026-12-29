package com.av.pixel.content;

import java.awt.image.BufferedImage;

/**
 * A picture as a few letters (blurha.sh), which the app draws while the real one is loading. The same steps as in
 * docs/ios-revamp/content/make_media.py, which made the first samples.
 */
final class BlurHash {

    private static final String LETTERS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#$%*+,-.:;=?@[]^_{|}~";
    /** Parts next to each other and under each other: our samples are tall */
    private static final int ACROSS = 3, DOWN = 5;
    private static final int WIDTH = 48, HEIGHT = 85;
    private static final int REACH = 3;

    private BlurHash () {
    }

    static String of (BufferedImage image) {
        double[][][] light = light(shrink(image));
        double[][] parts = new double[ACROSS * DOWN][];
        double strongest = 0;
        for (int j = 0; j < DOWN; j++) {
            for (int i = 0; i < ACROSS; i++) {
                double[] part = part(light, i, j);
                parts[j * ACROSS + i] = part;
                for (int c = 0; i + j > 0 && c < 3; c++) {
                    strongest = Math.max(strongest, Math.abs(part[c]));
                }
            }
        }
        int most = Math.clamp((int) (strongest * 166 - 0.5), 0, 82);
        StringBuilder hash = new StringBuilder(write(ACROSS - 1 + (DOWN - 1) * 9, 1)).append(write(most, 1))
                .append(write((colour(parts[0][0]) << 16) + (colour(parts[0][1]) << 8) + colour(parts[0][2]), 4));
        for (int n = 1; n < parts.length; n++) {
            double[] part = parts[n];
            double unit = (most + 1) / 166.0;
            hash.append(write(step(part[0] / unit) * 361 + step(part[1] / unit) * 19 + step(part[2] / unit), 2));
        }
        return hash.toString();
    }

    /** How much of this wave is in the picture. */
    private static double[] part (double[][][] light, int i, int j) {
        double[] sum = new double[3];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                double wave = Math.cos(Math.PI * j * y / HEIGHT) * Math.cos(Math.PI * i * x / WIDTH);
                for (int c = 0; c < 3; c++) {
                    sum[c] += wave * light[c][y][x];
                }
            }
        }
        for (int c = 0; c < 3; c++) {
            sum[c] *= (i + j == 0 ? 1.0 : 2.0) / (WIDTH * HEIGHT);
        }
        return sum;
    }

    /** From the numbers of a screen to real brightness. */
    private static double[][][] light (double[][][] picture) {
        for (double[][] colour : picture) {
            for (double[] row : colour) {
                for (int x = 0; x < row.length; x++) {
                    double part = row[x] / 255;
                    row[x] = part <= 0.04045 ? part / 12.92 : Math.pow((part + 0.055) / 1.055, 2.4);
                }
            }
        }
        return picture;
    }

    private static int colour (double light) {
        double part = light <= 0.0031308 ? light * 12.92 : 1.055 * Math.pow(light, 1 / 2.4) - 0.055;
        return (int) (Math.clamp(part, 0.0, 1.0) * 255 + 0.5);
    }

    private static int step (double value) {
        return Math.clamp((int) (Math.copySign(Math.sqrt(Math.abs(value)), value) * 9 + 9.5), 0, 18);
    }

    private static String write (int number, int length) {
        char[] text = new char[length];
        for (int i = length - 1; i >= 0; i--) {
            text[i] = LETTERS.charAt(number % 83);
            number /= 83;
        }
        return new String(text);
    }

    /** With the Lanczos filter, first the rows and then the columns, because the Python program does it like that. */
    private static double[][][] shrink (BufferedImage image) {
        double[][] acrossWeights = weights(image.getWidth(), WIDTH), downWeights = weights(image.getHeight(), HEIGHT);
        double[][][] rows = new double[3][image.getHeight()][WIDTH];
        int[] line = new int[image.getWidth()];
        for (int y = 0; y < image.getHeight(); y++) {
            image.getRGB(0, y, line.length, 1, line, 0, line.length);
            for (int c = 0; c < 3; c++) {
                int shift = 16 - 8 * c;
                for (int x = 0; x < WIDTH; x++) {
                    double sum = 0;
                    int from = (int) acrossWeights[x][0];
                    for (int n = 1; n < acrossWeights[x].length; n++) {
                        sum += acrossWeights[x][n] * (line[from + n - 1] >> shift & 0xff);
                    }
                    rows[c][y][x] = whole(sum);
                }
            }
        }
        double[][][] small = new double[3][HEIGHT][WIDTH];
        for (int c = 0; c < 3; c++) {
            for (int y = 0; y < HEIGHT; y++) {
                int from = (int) downWeights[y][0];
                for (int x = 0; x < WIDTH; x++) {
                    double sum = 0;
                    for (int n = 1; n < downWeights[y].length; n++) {
                        sum += downWeights[y][n] * rows[c][from + n - 1][x];
                    }
                    small[c][y][x] = whole(sum);
                }
            }
        }
        return small;
    }

    private static double whole (double value) {
        return Math.clamp(Math.floor(value + 0.5), 0.0, 255.0);
    }

    /** @return for each new point the first old one, and then how much each old one counts */
    private static double[][] weights (int before, int after) {
        double scale = (double) before / after;
        double wide = Math.max(1, scale);
        double[][] all = new double[after][];
        for (int i = 0; i < after; i++) {
            double middle = (i + 0.5) * scale;
            int from = Math.max(0, (int) (middle - REACH * wide + 0.5));
            int to = Math.min(before, (int) (middle + REACH * wide + 0.5));
            double[] weights = new double[1 + to - from];
            double sum = 0;
            for (int n = from; n < to; n++) {
                weights[1 + n - from] = lanczos((n + 0.5 - middle) / wide);
                sum += weights[1 + n - from];
            }
            for (int n = 1; n < weights.length; n++) {
                weights[n] /= sum;
            }
            weights[0] = from;
            all[i] = weights;
        }
        return all;
    }

    private static double lanczos (double x) {
        if (x == 0) {
            return 1;
        }
        return Math.abs(x) >= REACH ? 0 : REACH * Math.sin(Math.PI * x) * Math.sin(Math.PI * x / REACH) / (Math.PI * Math.PI * x * x);
    }
}
