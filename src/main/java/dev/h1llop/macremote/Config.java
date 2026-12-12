package dev.h1llop.macremote;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.*;

record Config(String host, int port, List<String> apps, boolean projectEnabled,
              String shortcut, Path uploadDirectory, long maxUploadBytes, int timeoutSeconds) {
    static Config load(Path path) throws IOException {
        Properties p = new Properties();
        if (Files.exists(path)) try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) { p.load(reader); }
        List<String> apps = Arrays.stream(p.getProperty("workspace.apps", "Safari,Terminal").split(","))
                .map(String::strip).filter(s -> !s.isEmpty()).toList();
        if (apps.isEmpty() || apps.size() > 20 || apps.stream().anyMatch(s -> s.startsWith("-") || s.contains("\n")))
            throw new IllegalArgumentException("workspace.apps: укажи имена приложений");
        String shortcut = p.getProperty("project.shortcut", "Mac Remote Project").strip();
        if (shortcut.isEmpty() || shortcut.startsWith("-")) throw new IllegalArgumentException("Некорректное имя команды");
        String directory = p.getProperty("upload.directory", "~/Downloads/MacRemote");
        if (directory.startsWith("~/")) directory = System.getProperty("user.home") + directory.substring(1);
        return new Config(p.getProperty("server.host", "0.0.0.0"), number(p,"server.port",8765,1,65535), apps,
                Boolean.parseBoolean(p.getProperty("project.enabled","false")), shortcut,
                Path.of(directory).toAbsolutePath().normalize(), number(p,"upload.max-mb",25,1,100) * 1024L * 1024,
                number(p,"action.timeout-seconds",60,1,300));
    }

    private static int number(Properties p, String key, int fallback, int min, int max) {
        int value = Integer.parseInt(p.getProperty(key, Integer.toString(fallback)));
        if (value < min || value > max) throw new IllegalArgumentException(key + ": допустимо " + min + "…" + max);
        return value;
    }

    static String token(Path path) throws IOException {
        if (!Files.exists(path)) {
            byte[] random = new byte[32]; new SecureRandom().nextBytes(random);
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            Files.writeString(path, token, StandardOpenOption.TRUNCATE_EXISTING);
        }
        if (Files.isSymbolicLink(path)) throw new IOException("Файл ключа не должен быть ссылкой");
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        String token = Files.readString(path).strip();
        if (!token.matches("[A-Za-z0-9_-]{43}")) throw new IOException("Повреждён ключ доступа. Удали .access-token для перевыпуска");
        return token;
    }
}
