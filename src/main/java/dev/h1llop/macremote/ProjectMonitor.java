package dev.h1llop.macremote;

import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.Map;

final class ProjectMonitor implements AutoCloseable {
    @FunctionalInterface interface Probe { int status(URI uri) throws IOException, InterruptedException; }
    private final Config config;
    private final Probe probe;
    private final HttpClient client;
    ProjectMonitor(Config config) {
        this.config=config;
        client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build();
        probe=uri -> {
            var response=client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(2)).GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            try(var body=response.body()) { return response.statusCode(); }
        };
    }
    ProjectMonitor(Config config, Probe probe) { this.config=config; this.probe=probe; client=null; }
    Map<String,Object> read() throws InterruptedException {
        if (!config.projectEnabled()) return Map.of("state","disabled","message","Проект не настроен");
        if (config.healthUrl()==null) return Map.of("state","unchecked","message","Для проверки состояния укажи project.health-url");
        try {
            int status=probe.status(config.healthUrl());
            return Map.of("state",status>=200 && status<300 ? "running" : "unavailable",
                    "message",status>=200 && status<300 ? "Проект отвечает" : "Проверка проекта: HTTP "+status);
        } catch (IOException e) { return Map.of("state","unavailable","message","Проект не отвечает по настроенному адресу"); }
    }
    @Override public void close() { if(client!=null) client.shutdownNow(); }
}
