package dev.h1llop.macremote;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/** Owns only the caffeinate process created by this server. */
final class KeepAwake implements AutoCloseable {
    @FunctionalInterface interface Starter { Process start() throws IOException; }
    private final Starter starter;
    private Process process;
    private boolean closed;
    KeepAwake() {
        this(() -> new ProcessBuilder("/usr/bin/caffeinate","-i","-w",Long.toString(ProcessHandle.current().pid()))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start());
    }
    KeepAwake(Starter starter) { this.starter = starter; }
    synchronized boolean active() { return process != null && process.isAlive(); }
    synchronized void set(boolean enabled) throws IOException, InterruptedException {
        if (closed) throw new IOException("Сервер завершает работу");
        if (!enabled) { stop(); return; }
        if (active()) return;
        process = starter.start();
        try {
            if (process.waitFor(150,TimeUnit.MILLISECONDS)) throw new IOException("Не удалось включить режим «Не засыпать»");
        } catch (IOException | InterruptedException e) { stop(); throw e; }
    }
    private void stop() {
        if (process != null && process.isAlive()) process.destroyForcibly();
        process = null;
    }
    @Override public synchronized void close() { closed = true; stop(); }
}
