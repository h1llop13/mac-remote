package dev.h1llop.macremote;

import org.junit.jupiter.api.*;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class MacActionsTest {
    static Config config(Path directory, boolean project, long limit) {
        return new Config("127.0.0.1",0,List.of("Safari","Terminal"),project,"Project; echo test",directory,limit,2);
    }
    @Test void passesShortcutNameAsSingleArgumentWithoutShell() throws Exception {
        var calls = new ArrayList<List<String>>();
        var actions = new MacActions(config(Path.of("."),true,100),(command,timeout) -> calls.add(command));
        actions.run("project");
        assertEquals(List.of(List.of("/usr/bin/shortcuts","run","Project; echo test")),calls);
        actions.run("workspace"); assertEquals(List.of("/usr/bin/open","-a","Safari"),calls.get(1));
        assertEquals(List.of("/usr/bin/open","-a","Terminal"),calls.get(2));
    }
    @Test void rejectsUnknownAndDisabledActions() {
        var actions = new MacActions(config(Path.of("."),false,100),(command,timeout) -> fail("Must not execute"));
        assertThrows(NoSuchElementException.class,() -> actions.run("rm -rf"));
        assertThrows(IllegalArgumentException.class,() -> actions.run("project"));
    }
    @Test void reportsFailedProcessAndTimeout() {
        assertThrows(IOException.class,() -> MacActions.executeProcess(List.of("/usr/bin/false"),Duration.ofSeconds(1)));
        long start = System.nanoTime();
        assertThrows(IOException.class,() -> MacActions.executeProcess(List.of("/bin/sleep","5"),Duration.ofMillis(70)));
        assertTrue(Duration.ofNanos(System.nanoTime()-start).toSeconds() < 3);
    }
}
