package dev.h1llop.macremote;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.net.URI;
import java.util.*;

record Config(String host, int port, List<String> apps, boolean projectEnabled,
              String shortcut, Path uploadDirectory, long maxUploadBytes, int timeoutSeconds,
              String stopShortcut, URI healthUrl, int lowBatteryPercent, long lowDiskBytes) {
    Config(String host, int port, List<String> apps, boolean enabled, String shortcut, Path uploads, long limit, int timeout) {
        this(host,port,apps,enabled,shortcut,uploads,limit,timeout,"",null,20,5L*1024*1024*1024);
    }
    static Config load(Path path) throws IOException {
        Properties p = new Properties();
        if (Files.exists(path)) try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) { p.load(reader); }
        return from(p,path);
    }
    static Config from(Properties p, Path path) {
        String enabledValue=p.getProperty("project.enabled","false").strip();
        boolean enabled=Boolean.parseBoolean(enabledValue);
        if(!enabledValue.equalsIgnoreCase("true") && !enabledValue.equalsIgnoreCase("false"))
            throw new IllegalArgumentException("Включение проекта: допустимы true или false");
        List<String> apps = Arrays.stream(p.getProperty("workspace.apps", "Safari,Terminal").split(","))
                .map(String::strip).filter(s -> !s.isEmpty()).toList();
        if (apps.isEmpty() || apps.size() > 20 || apps.stream().anyMatch(s -> s.startsWith("-") || s.contains("\n")))
            throw new IllegalArgumentException("workspace.apps: укажи имена приложений");
        String shortcut = p.getProperty("project.shortcut", "Mac Remote Project").strip();
        if ((enabled && shortcut.isEmpty()) || shortcut.startsWith("-")) throw new IllegalArgumentException("Укажи корректное имя команды запуска проекта");
        String stopShortcut = p.getProperty("project.stop-shortcut","").strip();
        if (stopShortcut.startsWith("-")) throw new IllegalArgumentException("Некорректное имя команды остановки");
        String health = p.getProperty("project.health-url","").strip();
        URI healthUrl = health.isEmpty() ? null : URI.create(health);
        if (healthUrl != null && ((!"http".equalsIgnoreCase(healthUrl.getScheme()) && !"https".equalsIgnoreCase(healthUrl.getScheme())) || healthUrl.getHost() == null
                || healthUrl.getUserInfo() != null || healthUrl.getFragment() != null))
            throw new IllegalArgumentException("project.health-url: нужен HTTP(S) адрес без пароля и фрагмента");
        String directory = p.getProperty("upload.directory", "~/Downloads/MacRemote");
        if(directory.isBlank() || directory.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Укажи папку загрузок без переводов строк и управляющих символов");
        if (directory.startsWith("~/")) directory = System.getProperty("user.home") + directory.substring(1);
        Path uploads=Path.of(directory);
        if(!uploads.isAbsolute()) uploads=path.toAbsolutePath().getParent().resolve(uploads);
        return new Config(p.getProperty("server.host", "0.0.0.0"), number(p,"server.port",8765,1,65535), apps,
                enabled, shortcut,
                uploads.toAbsolutePath().normalize(), number(p,"upload.max-mb",25,1,100) * 1024L * 1024,
                number(p,"action.timeout-seconds",60,1,300),stopShortcut,healthUrl,
                number(p,"alerts.battery-percent",20,1,100),number(p,"alerts.disk-free-gb",5,1,1000)*1024L*1024*1024);
    }

    private static int number(Properties p, String key, int fallback, int min, int max) {
        String label=switch(key) {
            case "server.port" -> "Порт сервера";
            case "upload.max-mb" -> "Размер файла";
            case "action.timeout-seconds" -> "Таймаут команды";
            case "alerts.battery-percent" -> "Порог заряда";
            case "alerts.disk-free-gb" -> "Порог свободного места";
            default -> key;
        };
        int value;
        try { value=Integer.parseInt(p.getProperty(key,Integer.toString(fallback))); }
        catch(NumberFormatException e) { throw new IllegalArgumentException(label+": нужно целое число"); }
        if (value < min || value > max) throw new IllegalArgumentException(label + ": допустимо " + min + "…" + max);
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
