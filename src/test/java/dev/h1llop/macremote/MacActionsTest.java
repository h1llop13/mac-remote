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
    @Test void sleepAndDisplayUseFixedCommands() throws Exception {
        var calls = new ArrayList<List<String>>();
        var actions = new MacActions(config(Path.of("."),false,100),(command,timeout) -> calls.add(command));
        actions.run("sleep"); actions.run("display-off");
        assertEquals(List.of(List.of("/usr/bin/pmset","sleepnow"),List.of("/usr/bin/pmset","displaysleepnow")),calls);
    }
    @Test void soundControlsOnlyRunTheThreeFixedScripts() throws Exception {
        var calls = new ArrayList<List<String>>();
        var actions = new MacActions(config(Path.of("."),false,100),(command,timeout) -> calls.add(command));
        for (String id : List.of("volume-up","volume-down","volume-mute")) {
            assertTrue(actions.supports(id));
            actions.run(id);
        }
        assertThrows(NoSuchElementException.class, () -> actions.run("volume-105"));
        assertEquals(3,calls.size());
        for (var call : calls) {
            assertEquals(List.of("/usr/bin/osascript","-e"),call.subList(0,2));
            assertEquals(3,call.size());
        }
        assertTrue(calls.get(0).getLast().contains("if v > 100 then set v to 100"));
        assertTrue(calls.get(1).getLast().contains("if v < 0 then set v to 0"));
        assertTrue(calls.get(2).getLast().contains("without output muted"));
    }
    @Test void screenshotIsReturnedAndTemporaryFileIsRemoved() throws Exception {
        var path = new Path[1];
        byte[] png = {(byte)137,80,78,71,13,10,26,10,1,2,3};
        var actions = new MacActions(config(Path.of("."),false,100),(command,timeout) -> {
            assertEquals(List.of("/usr/sbin/screencapture","-x","-m","-t","png"),command.subList(0,5));
            path[0] = Path.of(command.get(5)); java.nio.file.Files.write(path[0],png);
        });
        assertArrayEquals(png,actions.screenshot()); assertFalse(java.nio.file.Files.exists(path[0]));
    }
    @Test void failedScreenshotDoesNotLeaveAFile() throws Exception {
        var path = new Path[1];
        var actions = new MacActions(config(Path.of("."),false,100),(command,timeout) -> path[0] = Path.of(command.get(5)));
        assertThrows(IOException.class,actions::screenshot); assertFalse(java.nio.file.Files.exists(path[0]));
    }
    static Config projectConfig(Path folder) {
        return new Config("127.0.0.1",0,List.of("Safari"),true,"Start",folder,100,2,"Stop",
                java.net.URI.create("http://127.0.0.1:8080/health"),20,5L*1024*1024*1024);
    }
    @Test void restartStopsBeforeStartingAndIsUnavailableWithoutStopScenario() throws Exception {
        var calls=new ArrayList<List<String>>();
        var actions=new MacActions(projectConfig(Path.of(".")),(command,timeout) -> calls.add(command));
        actions.run("project-restart");
        assertEquals(List.of(List.of("/usr/bin/shortcuts","run","Stop"),List.of("/usr/bin/shortcuts","run","Start")),calls);
        var disabled=new MacActions(config(Path.of("."),true,100),(command,timeout) -> fail("Must not execute"));
        assertThrows(IllegalArgumentException.class,() -> disabled.run("project-stop"));
    }
    @Test void restartDoesNotStartAfterStopFailure() {
        var calls=new ArrayList<List<String>>();
        var actions=new MacActions(projectConfig(Path.of(".")),(command,timeout) -> { calls.add(command); throw new IOException("stop failed"); });
        assertThrows(IOException.class,() -> actions.run("project-restart"));
        assertEquals(1,calls.size()); assertEquals("Stop",calls.getFirst().getLast());
    }
}
