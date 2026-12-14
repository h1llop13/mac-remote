package dev.h1llop.macremote;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class AppPathsTest {
    @TempDir Path temp;
    @Test void desktopAndCliUseDifferentExplicitDirectories() {
        assertEquals(temp.resolve("home/Library/Application Support/MacRemote"),AppPaths.directory(true,temp.resolve("home"),temp.resolve("repo")));
        assertEquals(temp.resolve("repo"),AppPaths.directory(false,temp.resolve("home"),temp.resolve("repo")));
    }
    @Test void packagedDefaultsAreCopiedWithoutOverwritingUserSettings() throws Exception {
        AppPaths.prepare(temp); var file=temp.resolve("config.properties");
        assertTrue(Files.readString(file).contains("project.stop-shortcut="));
        Files.writeString(file,"workspace.apps=MyApp"); AppPaths.prepare(temp);
        assertEquals("workspace.apps=MyApp",Files.readString(file));
    }
    @Test void secondInstanceIsRejectedAndLockIsReleasedWithoutOpeningSockets() throws Exception {
        try(var first=new AppRuntime(temp)) { assertThrows(java.io.IOException.class,() -> new AppRuntime(temp)); }
        try(var next=new AppRuntime(temp)) {
            next.close(); assertThrows(java.io.IOException.class,next::start);
        }
    }
    @Test void appliesSettingsWhileStoppedWithoutStartingServerOrChangingToken() throws Exception {
        try(var app=new AppRuntime(temp)) {
            Path token=temp.resolve(".access-token"); Files.writeString(token,"private unchanged value");
            var store=new SettingsStore(app.configFile());
            store.save(java.util.Map.of("server.port","9876","upload.max-mb","42"),store.read().revision());
            app.applySettings();
            assertFalse(app.running()); assertEquals(9876,app.currentConfig().port());
            assertEquals(42L*1024*1024,app.currentConfig().maxUploadBytes());
            assertEquals("private unchanged value",Files.readString(token));
        }
    }
}
