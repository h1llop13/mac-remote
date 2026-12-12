package dev.h1llop.macremote;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class KeepAwakeTest {
    static final class FakeProcess extends Process {
        boolean alive = true;
        int stops;
        @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        @Override public InputStream getInputStream() { return InputStream.nullInputStream(); }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() { return 0; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) { return !alive; }
        @Override public int exitValue() { if (alive) throw new IllegalThreadStateException(); return 0; }
        @Override public void destroy() { alive=false; stops++; }
        @Override public Process destroyForcibly() { destroy(); return this; }
        @Override public boolean isAlive() { return alive; }
    }
    @Test void repeatedEnableDoesNotCreateDuplicateProcessesAndDisableStopsIt() throws Exception {
        var starts = new AtomicInteger(); var process = new FakeProcess();
        try (var awake = new KeepAwake(() -> { starts.incrementAndGet(); return process; })) {
            awake.set(true); awake.set(true); assertTrue(awake.active()); assertEquals(1,starts.get());
            awake.set(false); assertFalse(awake.active()); assertEquals(1,process.stops);
        }
    }
    @Test void shutdownStopsProcessAndPreventsRestart() throws Exception {
        var process = new FakeProcess(); var awake = new KeepAwake(() -> process);
        awake.set(true); awake.close(); awake.close();
        assertFalse(process.alive); assertEquals(1,process.stops);
        assertThrows(IOException.class,() -> awake.set(true));
    }
    @Test void reportsEarlyExitAndCanRestartAfterUnexpectedExit() throws Exception {
        var starts = new AtomicInteger();
        var dead = new FakeProcess(); dead.alive=false;
        var second = new FakeProcess(); var third = new FakeProcess();
        var processes = java.util.List.of(dead,second,third);
        var awake = new KeepAwake(() -> processes.get(starts.getAndIncrement()));
        assertThrows(IOException.class,() -> awake.set(true)); assertFalse(awake.active());
        awake.set(true); second.alive=false; assertFalse(awake.active());
        awake.set(true); assertEquals(3,starts.get()); assertTrue(third.alive); awake.close();
    }
}
