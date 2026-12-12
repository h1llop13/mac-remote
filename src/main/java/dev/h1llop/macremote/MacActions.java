package dev.h1llop.macremote;

import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

final class MacActions {
    @FunctionalInterface interface Executor { void execute(List<String> command, Duration timeout) throws IOException, InterruptedException; }
    private final Config config;
    private final Executor executor;
    MacActions(Config config, Executor executor) { this.config = config; this.executor = executor; }
    List<Map<String,Object>> list() {
        return List.of(
                Map.of("id","workspace","title","Рабочее окружение","description",String.join(" · ", config.apps()),"enabled",true),
                Map.of("id","project","title","Запустить проект","description",config.projectEnabled() ? config.shortcut() : "Сначала настрой команду на Mac","enabled",config.projectEnabled()),
                Map.of("id","lock","title","Заблокировать Mac","description","Потребуется пароль для входа","enabled",true));
    }
    void run(String id) throws IOException, InterruptedException {
        Duration timeout = Duration.ofSeconds(config.timeoutSeconds());
        switch (id) {
            case "workspace" -> {
                for (String app : config.apps()) executor.execute(List.of("/usr/bin/open", "-a", app), timeout);
            }
            case "project" -> {
                if (!config.projectEnabled()) throw new IllegalArgumentException("Сначала настрой project.shortcut и project.enabled в config.properties");
                executor.execute(List.of("/usr/bin/shortcuts", "run", config.shortcut()), timeout);
            }
            case "lock" -> executor.execute(List.of("/usr/bin/osascript", "-e",
                    "tell application \"System Events\" to key code 12 using {control down, command down}"), timeout);
            default -> throw new NoSuchElementException("Действие не найдено");
        }
    }
    static void executeProcess(List<String> command, Duration timeout) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS))
                throw new IOException("Истекло время ожидания. Проверь сценарий и разрешения macOS");
            if (process.exitValue() != 0)
                throw new IOException("macOS вернула ошибку (код " + process.exitValue() + "). Проверь приложение, команду и разрешения macOS");
        } finally {
            if (process.isAlive()) {
                try { process.descendants().forEach(ProcessHandle::destroyForcibly); }
                catch (RuntimeException e) { System.err.println("Нет доступа к дочерним процессам; останавливаем основной процесс"); }
                finally { process.destroyForcibly(); }
            }
        }
    }
}
