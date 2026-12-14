package com.coditas.visitortracker.photo;

import com.coditas.visitortracker.common.AppProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Default store (app.storage.type=local or unset). */
@Component
@ConditionalOnProperty(name = "app.storage.type", havingValue = "local", matchIfMissing = true)
public class LocalObjectStore implements ObjectStore {
    private final Path root;

    public LocalObjectStore(AppProperties props) {
        this.root = Path.of(props.photoDir()).toAbsolutePath().normalize();
        try { Files.createDirectories(root); } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private Path resolve(String key) {
        Path p = root.resolve(key).normalize();
        if (!p.startsWith(root)) throw new IllegalArgumentException("Invalid object key");
        return p;
    }

    @Override public void put(String key, byte[] bytes) {
        try {
            Path p = resolve(key);
            Files.createDirectories(p.getParent());
            Files.write(p, bytes);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    @Override public Optional<byte[]> get(String key) {
        try {
            Path p = resolve(key);
            return Files.exists(p) ? Optional.of(Files.readAllBytes(p)) : Optional.empty();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    @Override public void delete(String key) {
        try { Files.deleteIfExists(resolve(key)); } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    @Override public List<String> listKeys() {
        try (Stream<Path> s = Files.walk(root)) {
            return s.filter(Files::isRegularFile).map(p -> root.relativize(p).toString().replace('\\', '/')).toList();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    @Override public List<Entry> listEntries() {
        try (Stream<Path> s = Files.walk(root)) {
            return s.filter(Files::isRegularFile).map(p -> {
                try {
                    return new Entry(root.relativize(p).toString().replace('\\', '/'), Files.getLastModifiedTime(p).toInstant());
                } catch (IOException e) { return new Entry(root.relativize(p).toString().replace('\\', '/'), null); }
            }).toList();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
}
