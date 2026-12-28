package com.av.pixel.safety;

import lombok.AllArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Component
@AllArgsConstructor
public class MusicFfmpeg implements Music {

    private final Ffmpeg ffmpeg;

    @Override
    public byte[] under (byte[] video, byte[] music, int millis) {
        try (Ffmpeg.Folder folder = ffmpeg.folder()) {
            Path pictures = Files.write(folder.file("video.mp4"), video);
            Path sound = Files.write(folder.file("music.mp4"), music);
            Path out = folder.file("out.mp4");
            return ffmpeg.addMusic(pictures, sound, millis / 1000.0, out) ? Files.readAllBytes(out) : null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
