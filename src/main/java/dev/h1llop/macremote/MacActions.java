package dev.h1llop.macremote;

import java.io.IOException;
import java.time.Duration;
import java.nio.file.*;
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
                Map.of("id","project-stop","title","Остановить проект","description",config.stopShortcut().isEmpty() ? "Настрой команду остановки" : config.stopShortcut(),"enabled",canStopProject()),
                Map.of("id","project-restart","title","Перезапустить проект","description","Сначала остановка, затем запуск","enabled",canStopProject()),
                Map.of("id","lock","title","Заблокировать Mac","description","Потребуется пароль для входа","enabled",true),
                Map.of("id","display-off","title","Погасить экран","description","Mac продолжит работать","enabled",true),
                Map.of("id","sleep","title","Усыпить Mac","description","Пульт отключится до пробуждения","enabled",true),
                Map.of("id","volume-down","title","Тише","description","Убавить громкость на 5","enabled",true),
                Map.of("id","volume-mute","title","Переключить звук","description","Выключить или вернуть звук","enabled",true),
                Map.of("id","volume-up","title","Громче","description","Прибавить громкость на 5","enabled",true),
                Map.of("id","uploads","title","Открыть загрузки","description","Папка полученных файлов в Finder","enabled",true));
    }
    boolean supports(String id) { return list().stream().anyMatch(a -> a.get("id").equals(id)); }
    private boolean canStopProject() { return config.projectEnabled() && !config.stopShortcut().isEmpty(); }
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
            case "project-stop" -> {
                if (!canStopProject()) throw new IllegalArgumentException("Настрой project.enabled и project.stop-shortcut");
                executor.execute(List.of("/usr/bin/shortcuts","run",config.stopShortcut()),timeout);
            }
            case "project-restart" -> {
                run("project-stop");
                run("project");
            }
            case "lock" -> executor.execute(List.of("/usr/bin/osascript", "-e",
                    "tell application \"System Events\" to key code 12 using {control down, command down}"), timeout);
            case "display-off" -> executor.execute(List.of("/usr/bin/pmset","displaysleepnow"),timeout);
            case "sleep" -> executor.execute(List.of("/usr/bin/pmset","sleepnow"),timeout);
            case "volume-down", "volume-up", "volume-mute" -> {
                String script = switch (id) {
                    case "volume-down" -> "set v to (output volume of (get volume settings)) - 5\nif v < 0 then set v to 0\nset volume output volume v";
                    case "volume-up" -> "set v to (output volume of (get volume settings)) + 5\nif v > 100 then set v to 100\nset volume output volume v";
                    default -> "if output muted of (get volume settings) then\nset volume without output muted\nelse\nset volume with output muted\nend if";
                };
                executor.execute(List.of("/usr/bin/osascript", "-e", script), timeout);
            }
            case "uploads" -> executor.execute(List.of("/usr/bin/open",config.uploadDirectory().toString()),timeout);
            default -> throw new NoSuchElementException("Действие не найдено");
        }
    }
    byte[] screenshot() throws IOException, InterruptedException {
        Path image = Files.createTempFile("mac-remote-screen-",".png");
        try {
            try {
                executor.execute(List.of("/usr/sbin/screencapture","-x","-m","-t","png",image.toString()),
                        Duration.ofSeconds(config.timeoutSeconds()));
            } catch (IOException e) {
                throw new IOException("Не удалось снять экран. Проверь разрешение на запись экрана для Terminal/Java. " + e.getMessage(),e);
            }
            try (var input = Files.newInputStream(image)) {
                byte[] bytes = input.readNBytes(32*1024*1024+1);
                byte[] signature = {(byte)137,80,78,71,13,10,26,10};
                if (bytes.length > 32*1024*1024) throw new IOException("Скриншот превышает 32 МБ");
                if (bytes.length < 8 || !Arrays.equals(signature,Arrays.copyOf(bytes,8)))
                    throw new IOException("Скриншот недоступен. Разреши запись экрана для Terminal/Java в настройках macOS");
                return bytes;
            }
        } finally { Files.deleteIfExists(image); }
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
