package dev.h1llop.macremote;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

public final class Main {
    private Main() { }
    public static void main(String[] args) {
        try {
            if (!System.getProperty("os.name").startsWith("Mac")) throw new IllegalStateException("Для запуска нужен macOS");
            Config config = Config.load(Path.of("config.properties"));
            String token = Config.token(Path.of(".access-token"));
            RemoteServer server = new RemoteServer(config, token, new MacActions(config,MacActions::executeProcess));
            Runtime.getRuntime().addShutdownHook(new Thread(server::close));
            server.start();
            System.out.println("Mac Remote запущен. Адреса для iPhone (та же домашняя сеть):");
            server.hosts().stream().sorted().filter(s -> !s.startsWith("localhost") && !s.startsWith("127."))
                    .forEach(host -> System.out.println("  http://" + host));
            System.out.println("На Mac: http://127.0.0.1:" + server.port());
            System.out.println("Код подключения (6 цифр, действует 10 минут): " + server.pairingCode());
            System.out.println("QR-код и новый код подключения: открой страницу на Mac по адресу выше.");
            System.out.println("Файлы: " + config.uploadDirectory());
            System.out.println("Остановить: Ctrl+C. Mac должен оставаться включённым и не спать.");
            try {
                MacActions.executeProcess(List.of("/usr/bin/open","http://127.0.0.1:"+server.port()),Duration.ofSeconds(5));
            } catch (Exception e) { System.err.println("Страница не открылась автоматически. Открой адрес на Mac вручную."); }
        } catch (Exception e) {
            System.err.println("Не удалось запустить Mac Remote: " + e.getMessage()); System.exit(1);
        }
    }
}
