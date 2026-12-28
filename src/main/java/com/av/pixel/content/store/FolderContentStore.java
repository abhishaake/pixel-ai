package com.av.pixel.content.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Writes to a folder on this computer, for development. */
public class FolderContentStore implements ContentStore {

    private final Path publicRoot;
    private final Path privateRoot;

    public FolderContentStore (Path root) {
        this.publicRoot = root.resolve("public").toAbsolutePath().normalize();
        this.privateRoot = root.resolve("private").toAbsolutePath().normalize();
    }

    @Override
    public void put (String key, byte[] body, String type, boolean forever) {
        write(publicRoot, key, body);
    }

    @Override
    public void putPrivate (String key, byte[] body, String type) {
        write(privateRoot, key, body);
    }

    @Override
    public boolean has (String key) {
        return Files.exists(inside(publicRoot, key));
    }

    @Override
    public boolean hasPrivate (String key) {
        return Files.exists(inside(privateRoot, key));
    }

    @Override
    public byte[] get (String key) {
        try {
            Path file = inside(publicRoot, key);
            return Files.exists(file) ? Files.readAllBytes(file) : null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void write (Path root, String key, byte[] body) {
        try {
            Path file = inside(root, key);
            Files.createDirectories(file.getParent());
            Path unfinished = Files.createTempFile(file.getParent(), ".new", null);
            Files.write(unfinished, body);
            Files.move(unfinished, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path inside (Path root, String key) {
        Path file = root.resolve(key).normalize();
        if (!file.startsWith(root)) {
            throw new IllegalArgumentException("Not inside the content folder: " + key);
        }
        return file;
    }
}
