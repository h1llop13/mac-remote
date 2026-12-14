package dev.h1llop.macremote;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;

/** Local settings editor: validate first, preserve unknown keys, then replace atomically. */
final class SettingsStore {
    static final List<String> KEYS=List.of("workspace.apps","project.enabled","project.shortcut","project.stop-shortcut",
            "project.health-url","upload.directory","upload.max-mb","action.timeout-seconds","server.host","server.port",
            "alerts.battery-percent","alerts.disk-free-gb");
    record Snapshot(Map<String,String> values, String revision) { }
    record Saved(Snapshot snapshot, Config config) { }
    static final class Conflict extends IOException {
        Conflict() { super("Настройки изменились в другом окне или редакторе. Нажми «Перечитать» и повтори изменения."); }
    }
    private final Path file;
    SettingsStore(Path file) { this.file=file.toAbsolutePath().normalize(); }
    synchronized Snapshot read() throws IOException {
        byte[] bytes=bytes();
        return snapshot(properties(bytes),revision(bytes));
    }
    synchronized Saved save(Map<String,String> values, String expectedRevision) throws IOException {
        if(Files.isSymbolicLink(file)) throw new IOException("Конфиг является ссылкой. Отредактируй исходный файл вручную.");
        byte[] original=bytes();
        if(!revision(original).equals(expectedRevision)) throw new Conflict();
        Properties candidate=properties(original);
        for(var entry:values.entrySet()) {
            if(!KEYS.contains(entry.getKey()) || entry.getValue()==null) throw new IllegalArgumentException("Неизвестный параметр настроек");
            candidate.setProperty(entry.getKey(),entry.getValue());
        }
        Config config=Config.from(candidate,file);
        var writer=new StringWriter(); candidate.store(writer,"Mac Remote settings");
        byte[] encoded=writer.toString().getBytes(StandardCharsets.UTF_8);
        if(encoded.length>65536) throw new IllegalArgumentException("Настройки слишком большие");
        Files.createDirectories(file.getParent());
        Path temporary=Files.createTempFile(file.getParent(),".config-",".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            Files.write(temporary,encoded);
            if(!revision(bytes()).equals(expectedRevision)) throw new Conflict();
            if(Files.exists(file)) {
                Path backupTemp=Files.createTempFile(file.getParent(),".config-backup-",".tmp",
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                try {
                    Files.write(backupTemp,original);
                    Files.move(backupTemp,file.resolveSibling(file.getFileName()+".bak"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                } finally { Files.deleteIfExists(backupTemp); }
            }
            if(!revision(bytes()).equals(expectedRevision)) throw new Conflict();
            Files.move(temporary,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            return new Saved(snapshot(candidate,revision(encoded)),config);
        } finally { Files.deleteIfExists(temporary); }
    }
    private byte[] bytes() throws IOException {
        if(!Files.exists(file)) return new byte[0];
        try(var input=Files.newInputStream(file)) {
            byte[] data=input.readNBytes(65537);
            if(data.length>65536) throw new IOException("Файл настроек превышает 64 КБ");
            return data;
        }
    }
    private static Properties properties(byte[] bytes) throws IOException {
        var p=new Properties();
        try(var reader=new InputStreamReader(new ByteArrayInputStream(bytes),StandardCharsets.UTF_8)) { p.load(reader); }
        return p;
    }
    private static Snapshot snapshot(Properties current, String revision) throws IOException {
        var defaults=new Properties();
        try(var input=SettingsStore.class.getResourceAsStream("/config.example.properties")) {
            if(input==null) throw new IOException("Пример настроек отсутствует в сборке");
            try(var reader=new InputStreamReader(input,StandardCharsets.UTF_8)) { defaults.load(reader); }
        }
        Map<String,String> values=new LinkedHashMap<>();
        for(String key:KEYS) values.put(key,current.getProperty(key,defaults.getProperty(key,"")));
        return new Snapshot(Collections.unmodifiableMap(values),revision);
    }
    private static String revision(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch(NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
