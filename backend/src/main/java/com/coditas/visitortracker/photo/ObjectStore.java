package com.coditas.visitortracker.photo;

import java.util.List;
import java.util.Optional;

/** Where photo bytes live. Local disk for development; an S3-compatible adapter can implement the same interface. */
public interface ObjectStore {
    void put(String key, byte[] bytes);
    Optional<byte[]> get(String key);
    void delete(String key);
    List<String> listKeys();
}
