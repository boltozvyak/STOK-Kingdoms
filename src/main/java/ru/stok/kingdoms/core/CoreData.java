package ru.stok.kingdoms.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** Resolve the original demo's logical data names without depending on the process directory. */
final class CoreData {
    private static final Set<String> BUILT_IN = Set.of("production.csv", "rules.properties",
            "messages_ru.properties", "mill.txt", "crossing.txt");

    private CoreData() {}

    static InputStream stream(Path path) throws IOException {
        if (!path.isAbsolute() && path.getNameCount() == 2 && path.startsWith("data")
                && BUILT_IN.contains(path.getFileName().toString())) {
            String key = "/stokkingdoms/core/" + path.getFileName();
            InputStream resource = CoreData.class.getResourceAsStream(key);
            if (resource == null) throw new IOException("Missing built-in resource " + key);
            return resource;
        }
        return Files.newInputStream(path);
    }

    static String text(Path path) throws IOException {
        try (var in = stream(path)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
