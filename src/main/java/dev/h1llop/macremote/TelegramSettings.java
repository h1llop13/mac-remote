package dev.h1llop.macremote;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;

record TelegramSettings(boolean enabled, String token, Map<Long,String> recipients, String address) {
    static final TelegramSettings OFF = new TelegramSettings(false,"",Map.of(),"");
    static final String FILE = ".telegram.properties";
    TelegramSettings {
        token = token.strip();
        recipients = Map.copyOf(recipients);
        if (!token.isEmpty()) validateToken(token);
        if (recipients.size() > 20 || recipients.keySet().stream().anyMatch(id -> id <= 0))
            throw new IllegalArgumentException("Выбери до 20 личных чатов.");
        if (enabled && (token.isEmpty() || recipients.isEmpty()))
            throw new IllegalArgumentException("Укажи токен, найди пользователей и отметь получателей.");
    }

    static void validateToken(String value) {
        if (!value.matches("[0-9]{5,16}:[a-zA-Z0-9_-]{24,100}"))
            throw new IllegalArgumentException("Проверь токен от @BotFather.");
    }

    @Override public String toString() { return "TelegramSettings[enabled=" + enabled + "]"; }

    static TelegramSettings read(Path directory) throws IOException {
        Path file = directory.resolve(FILE);
        if (Files.isSymbolicLink(file)) throw new IOException("Файл Telegram не должен быть ссылкой.");
        if (!Files.exists(file)) return OFF;
        var props = new Properties();
        try (var reader = Files.newBufferedReader(file)) { props.load(reader); }
        var chats = new TreeMap<Long,String>();
        for (String key : props.stringPropertyNames()) {
            if (key.startsWith("chat.")) chats.put(Long.parseLong(key.substring(5)),props.getProperty(key));
        }
        return new TelegramSettings(Boolean.parseBoolean(props.getProperty("enabled")),
                props.getProperty("token",""), chats, props.getProperty("address",""));
    }

    void save(Path directory) throws IOException {
        Path file = directory.resolve(FILE);
        if (Files.isSymbolicLink(file)) throw new IOException("Файл Telegram не должен быть ссылкой.");
        var props = new Properties();
        props.setProperty("token",token);
        props.setProperty("enabled",Boolean.toString(enabled));
        props.setProperty("address",address);
        recipients.forEach((id,name) -> props.setProperty("chat."+id,name));
        Path tmp = Files.createTempFile(directory, ".telegram-", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            try (var out = Files.newBufferedWriter(tmp)) { props.store(out,"Mac Remote Telegram"); }
            Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }
}
