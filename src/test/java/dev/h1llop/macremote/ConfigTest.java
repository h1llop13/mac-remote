package dev.h1llop.macremote;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import static org.junit.jupiter.api.Assertions.*;

class ConfigTest {
    @TempDir Path temp;
    @Test void createsStablePrivateToken() throws Exception {
        Path path = temp.resolve("token"); String token = Config.token(path);
        assertTrue(token.matches("[A-Za-z0-9_-]{43}")); assertEquals(token,Config.token(path));
        assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(path));
    }
    @Test void readsUtf8ConfigAndValidatesPort() throws Exception {
        Path file = temp.resolve("config.properties");
        Files.writeString(file,"project.shortcut=Мой проект\nserver.port=8765\n");
        assertEquals("Мой проект",Config.load(file).shortcut());
        Files.writeString(file,"server.port=70000");
        assertThrows(IllegalArgumentException.class,() -> Config.load(file));
    }
    @Test void refusesTokenSymlink() throws Exception {
        Path real = temp.resolve("real"); Files.writeString(real,"x".repeat(43));
        Path link = temp.resolve("link"); Files.createSymbolicLink(link,real);
        assertThrows(java.io.IOException.class,() -> Config.token(link));
    }
}
