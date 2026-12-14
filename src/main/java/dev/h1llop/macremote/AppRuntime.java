package dev.h1llop.macremote;

import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.List;

final class AppRuntime implements AutoCloseable {
    private final Path directory;
    private final FileChannel lockFile;
    private final FileLock lock;
    private Config config;
    private RemoteServer server;
    private boolean closed;
    AppRuntime(Path directory) throws IOException {
        this.directory=directory;
        AppPaths.prepare(directory);
        try { config=Config.load(directory.resolve("config.properties")); }
        catch(IllegalArgumentException e) {
            config=Config.from(new java.util.Properties(),directory.resolve("config.properties"));
            System.err.println("Конфиг нужно исправить через настройки: "+e.getMessage());
        }
        lockFile=FileChannel.open(directory.resolve(".instance.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
        FileLock acquired=null;
        try { acquired=lockFile.tryLock(); } catch(OverlappingFileLockException ignored) { }
        if(acquired==null) { lockFile.close(); throw new IOException("Пульт уже запущен. Открой http://127.0.0.1:"+config.port()); }
        lock=acquired;
    }
    synchronized void start() throws IOException {
        if(closed) throw new IOException("Приложение завершает работу");
        if(server!=null) return;
        Config next=Config.load(configFile());
        startConfigured(next);
    }
    private void startConfigured(Config next) throws IOException {
        String token=Config.token(directory.resolve(".access-token"));
        var instance=new RemoteServer(next,token,new MacActions(next,MacActions::executeProcess));
        try { instance.start(); } catch(RuntimeException e) { instance.close(); throw e; }
        config=next; server=instance;
        System.out.println("Mac Remote запущен. На Mac: "+localUrl());
        instance.hosts().stream().sorted().filter(s -> !s.startsWith("localhost") && !s.startsWith("127."))
                .forEach(host -> System.out.println("На iPhone: http://"+host));
        System.out.println("Код подключения (6 цифр, 10 минут): "+instance.pairingCode());
        System.out.println("Файлы: "+next.uploadDirectory());
    }
    synchronized Config currentConfig() { return config; }
    synchronized void applySettings() throws IOException {
        if(closed) throw new IOException("Приложение завершает работу");
        Config next=Config.load(configFile());
        if(server==null) { config=next; return; }
        if(config.equals(next)) return;
        Config previous=config;
        stop();
        try { startConfigured(next); }
        catch(IOException | RuntimeException failure) {
            try { startConfigured(previous); }
            catch(IOException | RuntimeException recovery) {
                failure.addSuppressed(recovery);
                throw new IOException("Настройки сохранены, но сервер не запустился. Проверь порт и папку загрузок; исправь настройки и запусти сервер через меню.",failure);
            }
            throw new IOException("Настройки сохранены, но не применены. Сервер восстановлен с предыдущими параметрами. Проверь новый порт и папку загрузок.",failure);
        }
    }
    synchronized void stop() {
        if(server!=null) { server.close(); server=null; System.out.println("Сервер остановлен"); }
    }
    synchronized boolean running() { return server!=null; }
    synchronized String localUrl() { return "http://127.0.0.1:"+config.port(); }
    Path configFile() { return directory.resolve("config.properties"); }
    Path logFile() { return directory.resolve("server.log"); }
    synchronized Path uploadDirectory() { return config.uploadDirectory(); }
    static void open(String target) throws IOException,InterruptedException {
        MacActions.executeProcess(List.of("/usr/bin/open",target),Duration.ofSeconds(5));
    }
    @Override public synchronized void close() {
        closed=true;
        stop();
        try { if(lock.isValid()) lock.release(); lockFile.close(); } catch(IOException e) { System.err.println(e.getMessage()); }
    }
}
