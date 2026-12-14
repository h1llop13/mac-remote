package dev.h1llop.macremote;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SettingsStoreTest {
    @TempDir Path temp;
    @Test void defaultsAreAvailableWithoutCreatingOrOverwritingAFile() throws Exception {
        var store=new SettingsStore(temp.resolve("config.properties"));
        var snapshot=store.read();
        assertEquals("8765",snapshot.values().get("server.port"));
        assertEquals("Safari,Terminal",snapshot.values().get("workspace.apps"));
        assertFalse(Files.exists(temp.resolve("config.properties")));
        assertThrows(UnsupportedOperationException.class,() -> snapshot.values().put("server.port","1"));
    }
    @Test void savesUnicodePreservesUnknownKeysAndCreatesExactPrivateBackup() throws Exception {
        Path file=temp.resolve("config.properties");
        String original="# Мой комментарий\nserver.port=8765\ncustom.plugin=keep me\n";
        Files.writeString(file,original);
        Path token=temp.resolve(".access-token"); Files.writeString(token,"do not touch");
        var store=new SettingsStore(file); var snapshot=store.read();
        var saved=store.save(Map.of("workspace.apps","Заметки,Terminal","project.shortcut","Проект: старт",
                "project.health-url","http://127.0.0.1:8080/health?one=1&two=2","upload.directory","received"),snapshot.revision());
        assertEquals(List.of("Заметки","Terminal"),saved.config().apps());
        assertEquals(temp.resolve("received"),saved.config().uploadDirectory());
        var properties=new Properties();
        try(var reader=Files.newBufferedReader(file,StandardCharsets.UTF_8)) { properties.load(reader); }
        assertEquals("keep me",properties.getProperty("custom.plugin"));
        assertEquals("Проект: старт",properties.getProperty("project.shortcut"));
        assertEquals(original,Files.readString(temp.resolve("config.properties.bak")));
        assertEquals("do not touch",Files.readString(token));
        assertEquals(PosixFilePermissions.fromString("rw-------"),Files.getPosixFilePermissions(file));
        assertEquals(saved.snapshot().revision(),store.read().revision());
    }
    @ParameterizedTest @ValueSource(strings={"server.port=0","upload.max-mb=101","project.enabled=perhaps",
            "project.health-url=file:///tmp/test","upload.directory="})
    void invalidSettingsNeverReplaceCurrentFile(String change) throws Exception {
        Path file=temp.resolve("config.properties"); Files.writeString(file,"server.port=8765\n");
        var store=new SettingsStore(file); var snapshot=store.read();
        String[] parts=change.split("=",2);
        assertThrows(IllegalArgumentException.class,() -> store.save(Map.of(parts[0],parts[1]),snapshot.revision()));
        assertEquals("server.port=8765\n",Files.readString(file));
        assertFalse(Files.exists(temp.resolve("config.properties.bak")));
    }
    @Test void refusesToOverwriteAnExternalEdit() throws Exception {
        Path file=temp.resolve("config.properties"); Files.writeString(file,"server.port=8765");
        var store=new SettingsStore(file); var snapshot=store.read();
        Files.writeString(file,"server.port=9000\ncustom.key=external");
        assertThrows(SettingsStore.Conflict.class,() -> store.save(Map.of("server.port","9876"),snapshot.revision()));
        assertEquals("server.port=9000\ncustom.key=external",Files.readString(file));
    }
    @Test void rejectsUnsupportedFields() throws Exception {
        var store=new SettingsStore(temp.resolve("config.properties")); var snapshot=store.read();
        assertThrows(IllegalArgumentException.class,() -> store.save(Map.of("some.command","rm -rf /"),snapshot.revision()));
        assertFalse(Files.exists(temp.resolve("config.properties")));
    }
    @Test void symlinkIsNotReplacedByTheEditor() throws Exception {
        Path real=temp.resolve("real.properties"); Files.writeString(real,"server.port=8765");
        Path link=temp.resolve("config.properties"); Files.createSymbolicLink(link,real);
        var store=new SettingsStore(link); var snapshot=store.read();
        assertThrows(IOException.class,() -> store.save(Map.of("server.port","9876"),snapshot.revision()));
        assertTrue(Files.isSymbolicLink(link)); assertEquals("server.port=8765",Files.readString(real));
    }
    @Test void backupFailurePreservesConfigAndCleansTemporaryFiles() throws Exception {
        Path file=temp.resolve("config.properties"); Files.writeString(file,"server.port=8765");
        Files.createDirectory(temp.resolve("config.properties.bak"));
        var store=new SettingsStore(file); var snapshot=store.read();
        assertThrows(IOException.class,() -> store.save(Map.of("server.port","9876"),snapshot.revision()));
        assertEquals("server.port=8765",Files.readString(file));
        try(var files=Files.list(temp)) { assertFalse(files.anyMatch(p -> p.getFileName().toString().startsWith(".config-"))); }
    }
}
