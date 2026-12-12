package dev.h1llop.macremote;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.*;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class UploadStoreTest {
    @TempDir Path temp;
    private InputStream data(String text) { return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)); }
    @Test void savesUnicodeAndDoesNotOverwrite() throws Exception {
        var store = new UploadStore(temp,100);
        String encoded = URLEncoder.encode("Отчёт + 1.txt",StandardCharsets.UTF_8);
        String a = store.save(data("первый"),encoded), b = store.save(data("второй"),encoded);
        assertNotEquals(a,b); assertTrue(a.endsWith("Отчёт + 1.txt"));
        assertEquals("первый",Files.readString(temp.resolve(a))); assertEquals("второй",Files.readString(temp.resolve(b)));
    }
    @ParameterizedTest @ValueSource(strings = {"../secret", "%2e%2e%2fsecret", "..%5csecret", "%00bad", "%0Abad", ".", "..", ""})
    void rejectsPathsAndControlCharacters(String name) throws Exception {
        var store = new UploadStore(temp,100);
        assertThrows(IllegalArgumentException.class, () -> store.save(data("x"),name));
        try (var files = Files.list(temp)) { assertEquals(0,files.count()); }
    }
    @Test void enforcesStreamingLimitAndCleansUp() throws Exception {
        var store = new UploadStore(temp,3);
        assertThrows(UploadStore.TooLarge.class, () -> store.save(data("1234"),"test.txt"));
        try (var files = Files.list(temp)) { assertEquals(0,files.count()); }
        assertEquals("123",Files.readString(temp.resolve(store.save(data("123"),"test.txt"))));
    }
    @Test void removesPartialFileAfterReadFailure() throws Exception {
        var store = new UploadStore(temp,100);
        InputStream broken = new InputStream() { public int read() throws IOException { throw new IOException("disconnected"); } };
        assertThrows(IOException.class, () -> store.save(broken,"test.txt"));
        try (var files = Files.list(temp)) { assertEquals(0,files.count()); }
    }
}
