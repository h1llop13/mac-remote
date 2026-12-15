package dev.h1llop.macremote;

import com.sun.net.httpserver.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.net.URLDecoder;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

final class RemoteHandler implements HttpHandler, AutoCloseable {
    private final String instanceId = UUID.randomUUID().toString();
    private final Semaphore actionGate = new Semaphore(1);
    private final Semaphore uploadGate = new Semaphore(2);
    private final Config config;
    private final byte[] token;
    private final MacActions actions;
    private final UploadStore uploads;
    private final Set<String> hosts;
    private final Pairing pairing;
    final Invitations invitations = new Invitations(java.time.Clock.systemUTC());
    private final MacTools tools;
    private final KeepAwake awake;
    private final LiveScreen live;
    private final ProjectMonitor project;

    RemoteHandler(Config config, String token, MacActions actions, Set<String> hosts) throws IOException {
        this(config,token,actions,hosts,new Pairing(token));
    }
    RemoteHandler(Config config, String token, MacActions actions, Set<String> hosts, Pairing pairing) throws IOException {
        this(config,token,actions,hosts,pairing,new MacTools(),new KeepAwake());
    }
    RemoteHandler(Config config, String token, MacActions actions, Set<String> hosts, Pairing pairing,
                  MacTools tools, KeepAwake awake) throws IOException {
        this(config,token,actions,hosts,pairing,tools,awake,new LiveScreen());
    }
    RemoteHandler(Config config, String token, MacActions actions, Set<String> hosts, Pairing pairing,
                  MacTools tools, KeepAwake awake, LiveScreen live) throws IOException {
        this.live = live;
        this.config = config; this.token = token.getBytes(StandardCharsets.UTF_8); this.actions = actions;
        this.hosts = Set.copyOf(hosts); this.pairing = pairing;
        this.tools = tools; this.awake = awake;
        this.project = new ProjectMonitor(config);
        uploads = new UploadStore(config.uploadDirectory(), config.maxUploadBytes());
    }

    @Override public void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            try {
                headers(exchange);
                String host = exchange.getRequestHeaders().getFirst("Host");
                String origin = exchange.getRequestHeaders().getFirst("Origin");
                String path = exchange.getRequestURI().getPath();
                boolean landing = path.equals("/") && exchange.getRequestMethod().equals("GET");
                if (host == null || !hosts.contains(host.toLowerCase(Locale.ROOT)) ||
                        (origin != null && !origin.equals("http://" + host)) ||
                        (!landing && "cross-site".equals(exchange.getRequestHeaders().getFirst("Sec-Fetch-Site")))) {
                    json(exchange,403,Map.of("error","Запрос с другого сайта запрещён")); return;
                }
                if (path.equals("/api/invite")) {
                    if (!method(exchange,"POST")) return;
                    byte[] body = exchange.getRequestBody().readNBytes(44);
                    String key = new String(body, StandardCharsets.US_ASCII);
                    if (!key.matches("[A-Za-z0-9_-]{43}")) throw new IllegalArgumentException("Некорректная ссылка");
                    json(exchange,200,Map.of("token",invitations.redeem(key)));
                    return;
                }
                if (path.equals("/api/pair")) {
                    if (!method(exchange,"POST")) return;
                    byte[] body = exchange.getRequestBody().readNBytes(33);
                    if (body.length > 32) throw new IllegalArgumentException("Нужен код из 6 цифр");
                    String access = pairing.connect(new String(body,StandardCharsets.UTF_8).strip());
                    json(exchange,200,Map.of("token",access)); return;
                }
                if (path.equals("/api/pairing") || path.equals("/api/pairing/new") || path.equals("/api/pairing/qr")) {
                    localPairing(exchange,path); return;
                }
                if (path.startsWith("/api/")) {
                    String auth = exchange.getRequestHeaders().getFirst("Authorization");
                    if (auth == null || !auth.startsWith("Bearer ") || (!MessageDigest.isEqual(token,auth.substring(7).getBytes(StandardCharsets.UTF_8))
                            && !invitations.accepts(auth.substring(7)))) {
                        json(exchange,401,Map.of("error","Неверный ключ доступа")); return;
                    }
                    if (path.startsWith("/api/live/")) live(exchange,path,auth.substring(7));
                    else api(exchange,path);
                } else asset(exchange,path);
            } catch (LiveScreen.Failure e) {
                json(exchange,e.status,Map.of("error",e.getMessage()));
            } catch (Pairing.Rejected e) {
                if (e.status == 429) exchange.getResponseHeaders().set("Retry-After","60");
                json(exchange,e.status,Map.of("error",e.getMessage()));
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

    private void localPairing(HttpExchange x, String path) throws IOException {
        String host = x.getRequestHeaders().getFirst("Host");
        if (!x.getRemoteAddress().getAddress().isLoopbackAddress() ||
                !(host.startsWith("127.0.0.1:") || host.startsWith("localhost:"))) {
            json(x,403,Map.of("error","Код и QR доступны только на самом Mac через 127.0.0.1")); return;
        }
        if (!method(x,path.endsWith("/new") ? "POST" : "GET")) return;
        if (path.endsWith("/new")) pairing.renew();
        var code = pairing.current();
        List<String> addresses = hosts.stream().filter(h -> !h.startsWith("127.") && !h.startsWith("localhost:")).sorted().toList();
        if (path.endsWith("/qr")) {
            String query = x.getRequestURI().getRawQuery();
            if (query == null || !query.startsWith("address=")) throw new IllegalArgumentException("Выбери адрес Mac");
            String address = URLDecoder.decode(query.substring(8),StandardCharsets.UTF_8);
            if (!addresses.contains(address)) throw new IllegalArgumentException("Адрес не принадлежит Mac");
            send(x,200,"image/svg+xml",PairingQr.svg("http://"+address+"/#code="+code.value()));
        } else {
            json(x,200,Map.of("code",code.value(),"expiresAt",code.expiresAt().toString(),"addresses",addresses,
                    "token",new String(token,StandardCharsets.UTF_8)));
        }
    }

    private void live(HttpExchange x, String path, String owner) throws IOException, InterruptedException {
        if (!method(x,"POST")) return;
        String id = x.getRequestHeaders().getFirst("X-Live-Id");
        switch (path) {
            case "/api/live/start" -> {
                String mode = new String(x.getRequestBody().readNBytes(8),StandardCharsets.US_ASCII);
                if (!mode.equals("fast") && !mode.equals("clear")) throw new IllegalArgumentException("Выбери качество.");
                boolean guest = owner.startsWith("tg.");
                String session = live.start(owner,mode.equals("fast"),() -> !guest || invitations.accepts(owner));
                json(x,200,Map.of("id",session));
            }
            case "/api/live/frame" -> {
                long after;
                try { after = Long.parseLong(x.getRequestHeaders().getFirst("X-Live-After")); }
                catch (NumberFormatException e) { throw new IllegalArgumentException("Неверный номер кадра."); }
                if (after < 0) throw new IllegalArgumentException("Неверный номер кадра.");
                var frame = live.next(owner,id,after);
                if (frame == null) x.sendResponseHeaders(204,-1);
                else {
                    x.getResponseHeaders().set("X-Live-Sequence",Long.toString(frame.number()));
                    send(x,200,"image/jpeg",frame.jpeg());
                }
            }
            case "/api/live/stop" -> {
                live.stop(owner,id);
                x.sendResponseHeaders(204,-1);
            }
            default -> throw new NoSuchElementException("Нет такого действия");
        }
    }

    private void api(HttpExchange x, String path) throws IOException, InterruptedException {
        if (path.equals("/api/status")) {
            if (!method(x,"GET")) return;
            var computer=SystemStatus.read(config.uploadDirectory());
            var battery=tools.battery();
            var projectState=project.read();
            json(x,200,Map.of("instanceId",instanceId,"name","Mac Remote","time",Instant.now().toString(),"maxUploadBytes",config.maxUploadBytes(),
                    "actionTimeoutMs",config.timeoutSeconds() * 1000L * Math.max(2,config.apps().size()) + 10000,
                    "computer",computer,"battery",battery,"keepAwake",awake.active(),"project",projectState,
                    "alerts",Alerts.create(config,computer,battery,projectState)));
        } else if (path.equals("/api/clipboard")) {
            try {
                if (x.getRequestMethod().equals("GET")) {
                    json(x,200,Map.of("text",tools.clipboard()));
                } else if (x.getRequestMethod().equals("POST")) {
                    byte[] text = x.getRequestBody().readNBytes(MacTools.TEXT_LIMIT+1);
                    if (text.length > MacTools.TEXT_LIMIT) { json(x,413,Map.of("error","Текст превышает 64 КБ")); return; }
                    tools.clipboard(text); json(x,200,Map.of("message","Текст в буфере Mac"));
                } else {
                    x.getResponseHeaders().set("Allow","GET, POST"); json(x,405,Map.of("error","Метод не поддерживается"));
                }
            } catch (IOException e) { json(x,502,Map.of("error",e.getMessage())); }
        } else if (path.equals("/api/awake")) {
            if (!method(x,"POST")) return;
            String value = new String(x.getRequestBody().readNBytes(8),StandardCharsets.UTF_8);
            if (!value.equals("on") && !value.equals("off")) throw new IllegalArgumentException("Нужно передать on или off");
            if (!actionGate.tryAcquire()) { json(x,409,Map.of("error","Другое действие ещё выполняется")); return; }
            try {
                try { awake.set(value.equals("on")); }
                catch (IOException e) { json(x,502,Map.of("error",e.getMessage())); return; }
                json(x,200,Map.of("keepAwake",awake.active()));
            } finally { actionGate.release(); }
        } else if (path.equals("/api/actions")) {
            if (!method(x,"GET")) return;
            json(x,200,actions.list());
        } else if (path.equals("/api/screenshot")) {
            if (!method(x,"POST")) return;
            if (!actionGate.tryAcquire()) { json(x,409,Map.of("error","Другое действие ещё выполняется")); return; }
            try {
                byte[] image;
                try { image = actions.screenshot(); }
                catch (IOException e) { json(x,502,Map.of("error",e.getMessage())); return; }
                x.getResponseHeaders().set("Content-Disposition","inline; filename=\"mac-screenshot.png\"");
                send(x,200,"image/png",image);
            } finally { actionGate.release(); }
        } else if (path.startsWith("/api/actions/")) {
            if (!method(x,"POST")) return;
            String id = path.substring("/api/actions/".length());
            if (!actions.supports(id)) throw new NoSuchElementException("Действие не найдено");
            if (!actionGate.tryAcquire()) { json(x,409,Map.of("error","Другое действие ещё выполняется")); return; }
            try {
                try {
                    if (id.equals("sleep") || id.equals("lock") || id.equals("display-off")) live.stopAll();
                    if (id.equals("sleep")) awake.set(false);
                    actions.run(id);
                }
                catch (IOException e) {
                    System.err.println("Действие " + id + ": " + e.getMessage());
                    json(x,502,Map.of("error",e.getMessage())); return;
                }
                System.out.println(Instant.now() + " action=" + id + " OK");
                json(x,200,Map.of("message","Действие выполнено","keepAwake",awake.active()));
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
        x.getResponseHeaders().set("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self' blob:; base-uri 'none'; frame-ancestors 'none'; form-action 'self'");
    }
    private void json(HttpExchange x, int status, Object body) throws IOException { send(x,status,"application/json; charset=utf-8",Json.encode(body).getBytes(StandardCharsets.UTF_8)); }
    private void send(HttpExchange x, int status, String type, byte[] body) throws IOException {
        x.getResponseHeaders().set("Content-Type",type); x.sendResponseHeaders(status,body.length);
        x.getResponseBody().write(body);
    }
    @Override public void close() { live.close(); awake.close(); project.close(); }
}
