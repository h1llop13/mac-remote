package dev.h1llop.macremote;

import com.sun.net.httpserver.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

final class RemoteHandler implements HttpHandler {
    private final Semaphore actionGate = new Semaphore(1);
    private final Semaphore uploadGate = new Semaphore(2);
    private final Config config;
    private final byte[] token;
    private final MacActions actions;
    private final UploadStore uploads;
    private final Set<String> hosts;

    RemoteHandler(Config config, String token, MacActions actions, Set<String> hosts) throws IOException {
        this.config = config; this.token = token.getBytes(StandardCharsets.UTF_8); this.actions = actions;
        this.hosts = Set.copyOf(hosts);
        uploads = new UploadStore(config.uploadDirectory(), config.maxUploadBytes());
    }

    @Override public void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            try {
                headers(exchange);
                String host = exchange.getRequestHeaders().getFirst("Host");
                String origin = exchange.getRequestHeaders().getFirst("Origin");
                if (host == null || !hosts.contains(host.toLowerCase(Locale.ROOT)) ||
                        (origin != null && !origin.equals("http://" + host)) ||
                        "cross-site".equals(exchange.getRequestHeaders().getFirst("Sec-Fetch-Site"))) {
                    json(exchange,403,Map.of("error","Запрос с другого сайта запрещён")); return;
                }
                String path = exchange.getRequestURI().getPath();
                if (path.startsWith("/api/")) {
                    String auth = exchange.getRequestHeaders().getFirst("Authorization");
                    if (auth == null || !auth.startsWith("Bearer ") || !MessageDigest.isEqual(token,auth.substring(7).getBytes(StandardCharsets.UTF_8))) {
                        json(exchange,401,Map.of("error","Неверный ключ доступа")); return;
                    }
                    api(exchange,path);
                } else asset(exchange,path);
            } catch (UploadStore.TooLarge e) { json(exchange,413,Map.of("error","Файл превышает лимит"));
            } catch (IllegalArgumentException e) { json(exchange,400,Map.of("error",e.getMessage()));
            } catch (NoSuchElementException e) { json(exchange,404,Map.of("error",e.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); json(exchange,503,Map.of("error","Сервер завершает работу"));
            } catch (IOException e) {
                System.err.println("Ошибка запроса: " + e.getMessage());
                json(exchange,500,Map.of("error","Не удалось выполнить запрос. Проверь журнал в терминале и настройки macOS"));
            }
        }
    }

    private void api(HttpExchange x, String path) throws IOException, InterruptedException {
        if (path.equals("/api/status")) {
            if (!method(x,"GET")) return;
            json(x,200,Map.of("name","Mac Remote","time",Instant.now().toString(),"maxUploadBytes",config.maxUploadBytes(),
                    "actionTimeoutMs",config.timeoutSeconds() * 1000L * Math.max(1,config.apps().size()) + 10000));
        } else if (path.equals("/api/actions")) {
            if (!method(x,"GET")) return;
            json(x,200,actions.list());
        } else if (path.startsWith("/api/actions/")) {
            if (!method(x,"POST")) return;
            String id = path.substring("/api/actions/".length());
            if (!Set.of("workspace","project","lock").contains(id)) throw new NoSuchElementException("Действие не найдено");
            if (!actionGate.tryAcquire()) { json(x,409,Map.of("error","Другое действие ещё выполняется")); return; }
            try {
                try { actions.run(id); }
                catch (IOException e) {
                    System.err.println("Действие " + id + ": " + e.getMessage());
                    json(x,502,Map.of("error",e.getMessage())); return;
                }
                System.out.println(Instant.now() + " action=" + id + " OK");
                json(x,200,Map.of("message","Действие выполнено"));
            } finally { actionGate.release(); }
        } else if (path.equals("/api/upload")) {
            if (!method(x,"POST")) return;
            String length = x.getRequestHeaders().getFirst("Content-Length");
            if (length != null && Long.parseLong(length) > config.maxUploadBytes()) throw new UploadStore.TooLarge();
            if (!uploadGate.tryAcquire()) { json(x,429,Map.of("error","Уже передаются два файла. Повтори позже")); return; }
            try {
                String saved = uploads.save(x.getRequestBody(),x.getRequestHeaders().getFirst("X-File-Name"));
                json(x,201,Map.of("message","Файл сохранён на Mac","filename",saved));
            } finally { uploadGate.release(); }
        } else json(x,404,Map.of("error","Адрес не найден"));
    }

    private void asset(HttpExchange x, String path) throws IOException {
        String file = switch (path) { case "/" -> "index.html"; case "/app.js" -> "app.js"; case "/style.css" -> "style.css"; default -> null; };
        if (file == null) { json(x,404,Map.of("error","Адрес не найден")); return; }
        if (!method(x,"GET")) return;
        try (var input = getClass().getResourceAsStream("/web/" + file)) {
            if (input == null) throw new IOException("Missing web asset");
            String type = file.endsWith(".js") ? "text/javascript" : file.endsWith(".css") ? "text/css" : "text/html";
            send(x,200,type + "; charset=utf-8",input.readAllBytes());
        }
    }
    private boolean method(HttpExchange x, String expected) throws IOException {
        if (x.getRequestMethod().equals(expected)) return true;
        x.getResponseHeaders().set("Allow",expected); json(x,405,Map.of("error","Метод не поддерживается")); return false;
    }
    private void headers(HttpExchange x) {
        x.getResponseHeaders().set("Cache-Control","no-store");
        x.getResponseHeaders().set("X-Content-Type-Options","nosniff");
        x.getResponseHeaders().set("Referrer-Policy","no-referrer");
        x.getResponseHeaders().set("X-Frame-Options","DENY");
        x.getResponseHeaders().set("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'");
    }
    private void json(HttpExchange x, int status, Object body) throws IOException { send(x,status,"application/json; charset=utf-8",Json.encode(body).getBytes(StandardCharsets.UTF_8)); }
    private void send(HttpExchange x, int status, String type, byte[] body) throws IOException {
        x.getResponseHeaders().set("Content-Type",type); x.sendResponseHeaders(status,body.length);
        x.getResponseBody().write(body);
    }
}
