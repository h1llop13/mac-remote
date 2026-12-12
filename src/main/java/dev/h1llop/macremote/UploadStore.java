package dev.h1llop.macremote;

import java.io.*;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;

final class UploadStore {
    static final class TooLarge extends IOException { }
    private final Path directory;
    private final long limit;
    UploadStore(Path directory, long limit) throws IOException {
        Files.createDirectories(directory);
        this.directory = directory.toRealPath(); this.limit = limit;
    }
    String save(InputStream input, String encodedName) throws IOException {
        if (encodedName == null) throw new IllegalArgumentException("Не указано имя файла");
        String name = URLDecoder.decode(encodedName, StandardCharsets.UTF_8);
        if (name.isBlank() || name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\")
                || name.codePoints().anyMatch(Character::isISOControl) || name.getBytes(StandardCharsets.UTF_8).length > 180)
            throw new IllegalArgumentException("Недопустимое имя файла (максимум 180 байт UTF-8)");
        Path temporary = Files.createTempFile(directory, ".upload-", ".part");
        try {
            try (var output = Files.newOutputStream(temporary)) {
                byte[] buffer = new byte[8192]; long total = 0;
                for (int n; (n = input.read(buffer)) != -1;) {
                    total += n;
                    if (total > limit) throw new TooLarge();
                    output.write(buffer,0,n);
                }
            }
            String saved = UUID.randomUUID().toString().substring(0,8) + "-" + name;
            Files.move(temporary, directory.resolve(saved));
            return saved;
        } finally { Files.deleteIfExists(temporary); }
    }
}
