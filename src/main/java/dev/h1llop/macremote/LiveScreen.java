package dev.h1llop.macremote;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** One viewer. Capture drains independently, retaining only the most recent complete frame. */
final class LiveScreen implements AutoCloseable {
    interface Source extends AutoCloseable {
        InputStream input();
        String ended();
        void close();
    }
    @FunctionalInterface interface Factory { Source open(boolean fast, boolean guest) throws IOException; }
    record Frame(long number, byte[] jpeg) {}
    static final class Failure extends RuntimeException {
        final int status;
        Failure(int status, String message) { super(message); this.status = status; }
    }

    private static Source nativeSource(boolean fast, boolean guest) throws IOException {
        String path = System.getProperty("macremote.capture", "");
        if (path.isBlank() || !Files.isExecutable(Path.of(path)))
            throw new Failure(503,"Для прямого эфира запусти MacRemote.app версии 0.8 или новее.");
        var args = new ArrayList<String>();
        args.add(path);
        if (fast) args.add("--fast");
        if (guest) args.add("--guest");
        var process = new ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        return new Source() {
            public InputStream input() { return process.getInputStream(); }
            public String ended() {
                try {
                    if (process.waitFor(300,TimeUnit.MILLISECONDS)) {
                        return switch (process.exitValue()) {
                            case 0 -> "Показ остановлен на Mac.";
                            case 2 -> "Разреши запись экрана на Mac в «Конфиденциальность и безопасность» и перезапусти приложение.";
                            case 3 -> "На Mac отклонили показ экрана.";
                            default -> "Захват прерван. Проверь разрешение на запись экрана на Mac.";
                        };
                    }
                } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return "Показ экрана прерван.";
            }
            public void close() {
                if (process.isAlive()) process.destroyForcibly();
                try { process.getOutputStream().close(); } catch (IOException ignored) { }
            }
        };
    }

    private static final class Viewer {
        final String id = UUID.randomUUID().toString();
        final String owner;
        final Source source;
        final BooleanSupplier valid;
        final long started = System.nanoTime();
        long lastRequest = started;
        Frame latest;
        String error;
        Viewer(String owner, Source source, BooleanSupplier valid) {
            this.owner = owner; this.source = source; this.valid = valid;
        }
    }

    private final Factory factory;
    private Viewer active;
    private boolean closed;
    LiveScreen() { this(LiveScreen::nativeSource); }
    LiveScreen(Factory factory) { this.factory = factory; }

    synchronized String start(String owner, boolean fast, BooleanSupplier valid) {
        if (closed) throw new Failure(503,"Сервер остановлен.");
        if (active != null && active.error == null) throw new Failure(409,"Экран уже показывается. Останови текущий показ на Mac.");
        Source source;
        try { source = factory.open(fast,owner.startsWith("tg.")); }
        catch (IOException e) { throw new Failure(503,"Не удалось запустить захват экрана на Mac."); }
        var viewer = new Viewer(owner,source,valid);
        active = viewer;
        Thread.startVirtualThread(() -> read(viewer));
        Thread.startVirtualThread(() -> watchdog(viewer));
        return viewer.id;
    }

    private void read(Viewer viewer) {
        long number = 0;
        try (var in = new DataInputStream(new BufferedInputStream(viewer.source.input()))) {
            while (true) {
                int size = in.readInt();
                if (size < 4 || size > 4*1024*1024) throw new IOException();
                byte[] jpeg = new byte[size];
                in.readFully(jpeg);
                if (jpeg[0] != -1 || jpeg[1] != (byte)0xd8 || jpeg[size-2] != -1 || jpeg[size-1] != (byte)0xd9)
                    throw new IOException();
                synchronized (this) {
                    if (active != viewer || viewer.error != null) return;
                    viewer.latest = new Frame(++number, jpeg);
                    notifyAll();
                }
            }
        } catch (IOException e) { finish(viewer, viewer.source.ended()); }
    }

    private void watchdog(Viewer viewer) {
        while (true) {
            try { Thread.sleep(500); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); finish(viewer,"Показ завершён."); return; }
            synchronized (this) {
                if (active != viewer || viewer.error != null) return;
                long now = System.nanoTime();
                if (!viewer.valid.getAsBoolean()) finish(viewer,"Доступ отозван.");
                else if (now-viewer.lastRequest > TimeUnit.SECONDS.toNanos(5)) finish(viewer,"Соединение прервано.");
                else if (viewer.latest == null && now-viewer.started > TimeUnit.SECONDS.toNanos(45))
                    finish(viewer,"Нет изображения. Проверь разрешение и запрос на Mac.");
            }
        }
    }

    private Viewer current(String owner, String id) {
        if (active == null || !active.id.equals(id) || !active.owner.equals(owner))
            throw new Failure(410,"Показ завершён.");
        return active;
    }

    synchronized Frame next(String owner, String id, long after) throws InterruptedException {
        Viewer viewer = current(owner,id);
        viewer.lastRequest = System.nanoTime();
        long until = viewer.lastRequest + TimeUnit.MILLISECONDS.toNanos(800);
        while (viewer.error == null && (viewer.latest == null || viewer.latest.number() <= after)) {
            long remaining = until - System.nanoTime();
            if (remaining <= 0) return null;
            TimeUnit.NANOSECONDS.timedWait(this,remaining);
        }
        if (viewer.error != null) throw new Failure(410,viewer.error);
        if (!viewer.valid.getAsBoolean()) {
            finish(viewer,"Доступ отозван.");
            throw new Failure(401,"Доступ отозван.");
        }
        return viewer.latest;
    }

    synchronized void stop(String owner, String id) { finish(current(owner,id),"Показ остановлен."); }
    synchronized void stopAll() { if (active != null) finish(active,"Показ остановлен."); }
    private synchronized void finish(Viewer viewer, String error) {
        if (viewer.error != null) return;
        viewer.error = error;
        viewer.latest = null;
        notifyAll();
        viewer.source.close();
    }
    @Override public synchronized void close() { closed = true; stopAll(); active = null; }
}
