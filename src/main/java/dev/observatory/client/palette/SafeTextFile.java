package dev.observatory.client.palette;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.function.Function;

/**
 * A small UTF-8 file in the game profile that a player may edit by hand. Writes replace it whole, so
 * a crash never leaves half a file. A file that could not be read is never silently replaced: the
 * first write after a failed read copies it aside as {@code <name>.unreadable-<millis>}.
 */
public final class SafeTextFile {
    private final Path file;
    private final int maxBytes;
    private boolean keepUnreadable;

    public SafeTextFile(Path file, int maxBytes) {
        this.file = file;
        this.maxBytes = maxBytes;
    }

    public Path file() { return file; }

    /** The file's text, or empty when there is no file yet. Reading never creates anything. */
    public Optional<String> read() throws IOException {
        keepUnreadable = false;
        try {
            if (Files.size(file) > maxBytes) {
                keepUnreadable = true;
                throw new IOException(file.getFileName() + " is larger than " + maxBytes + " bytes");
            }
            return Optional.of(Files.readString(file, StandardCharsets.UTF_8));
        } catch (NoSuchFileException exception) {
            return Optional.empty();
        }
    }

    /**
     * Reads the file and decodes it, or returns {@code missing} when there is no file. A decoder
     * that throws marks the file unreadable, so the next write keeps a copy.
     */
    public <T> T read(Function<String, T> decoder, T missing) throws IOException {
        var text = read();
        if (text.isEmpty()) return missing;
        try {
            return decoder.apply(text.get());
        } catch (RuntimeException exception) {
            keepUnreadable = true;
            throw new IOException("Unreadable " + file, exception);
        }
    }

    public void write(String text) throws IOException {
        Path folder = file.getParent();
        Files.createDirectories(folder);
        if (keepUnreadable && Files.exists(file)) {
            Path aside = folder.resolve(file.getFileName() + ".unreadable-" + System.currentTimeMillis());
            Files.copy(file, aside, StandardCopyOption.COPY_ATTRIBUTES);
        }
        keepUnreadable = false;
        Path temporary = Files.createTempFile(folder, file.getFileName() + "-", ".tmp");
        try {
            Files.writeString(temporary, text, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
