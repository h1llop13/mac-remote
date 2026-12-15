package dev.h1llop.macremote;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

@Tag("network")
class RemoteServerTest {
    @TempDir Path temp;
    RemoteServer server;
    HttpClient client;
    AtomicInteger executions;
    MacActions.Executor executor;
    final String token = "test-access-token";
    @BeforeEach void setup() {
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        executions = new AtomicInteger(); executor = (command,timeout) -> executions.incrementAndGet();
    }
    void start() throws Exception {
        Config config = MacActionsTest.config(temp,false,16);
        server = new RemoteServer(config,token,new MacActions(config,executor)); server.start();
    }
    URI uri(String path) { return URI.create("http://127.0.0.1:"+server.port()+path); }
    HttpRequest.Builder request(String path) { return HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(5)).header("Authorization","Bearer "+token); }
    HttpResponse<String> send(HttpRequest request) throws Exception { return client.send(request,HttpResponse.BodyHandlers.ofString()); }
    @AfterEach void stop() { if (server != null) server.close(); client.close(); }
    @Test void servesUiAndProtectsAllApiEndpoints() throws Exception {
        start();
        assertEquals(Set.of("localhost:"+server.port(),"127.0.0.1:"+server.port()),server.hosts());
        var page = send(HttpRequest.newBuilder(uri("/")).GET().build());
        assertEquals(200,page.statusCode()); assertTrue(page.body().contains("Mac Remote"));
        assertTrue(page.headers().firstValue("Content-Security-Policy").orElseThrow().contains("frame-ancestors 'none'"));
        for (String path : List.of("/api/status","/api/actions","/api/actions/lock","/api/upload"))
            assertEquals(401,send(HttpRequest.newBuilder(uri(path)).GET().build()).statusCode());
        assertEquals(401,send(HttpRequest.newBuilder(uri("/api/status")).header("Authorization","Bearer wrong").GET().build()).statusCode());
        assertEquals(200,send(request("/api/status").GET().build()).statusCode()); assertEquals(0,executions.get());
    }
    @Test void telegramLandingIssuesAnIndependentRevocableSession() throws Exception {
        start();
        String key = server.invitations().issue(1234);
        assertEquals(200,send(request("/").header("Sec-Fetch-Site","cross-site").GET().build()).statusCode());
        var attempt = HttpRequest.newBuilder(uri("/api/invite")).POST(HttpRequest.BodyPublishers.ofString(key));
        assertEquals(403,send(attempt.copy().header("Sec-Fetch-Site","cross-site").build()).statusCode());
        var response = send(attempt.build());
        assertEquals(200,response.statusCode());
        String session = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.body()).get("token").asText();
        assertNotEquals(token,session);
        assertEquals(410,send(attempt.build()).statusCode());
        var guest = HttpRequest.newBuilder(uri("/api/actions")).header("Authorization","Bearer "+session).GET().build();
        assertEquals(200,send(guest).statusCode());
        server.invitations().retain(Set.of());
        assertEquals(401,send(guest).statusCode());
        assertEquals(200,send(request("/api/actions").GET().build()).statusCode());
        assertEquals(404,send(request("/.telegram.properties").GET().build()).statusCode());
    }
    @Test void rejectsForeignOriginAndUnsafeMethods() throws Exception {
        start();
        assertEquals(403,send(request("/api/actions/lock").header("Origin","https://evil.example").POST(HttpRequest.BodyPublishers.noBody()).build()).statusCode());
        assertEquals(405,send(request("/api/actions/lock").GET().build()).statusCode());
        assertEquals(404,send(request("/api/actions/unknown").POST(HttpRequest.BodyPublishers.noBody()).build()).statusCode());
        assertEquals(404,send(request("/config.properties").GET().build()).statusCode());
        assertEquals(0,executions.get());
    }
    @Test void rejectsDnsRebindingHost() throws Exception {
        start();
        try (var socket = new java.net.Socket("127.0.0.1",server.port())) {
            socket.setSoTimeout(2000);
            socket.getOutputStream().write(("GET / HTTP/1.1\r\nHost: evil.example:"+server.port()+"\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            assertTrue(new String(socket.getInputStream().readAllBytes(),StandardCharsets.UTF_8).startsWith("HTTP/1.1 403"));
        }
    }
    @Test void acceptsUploadAndRejectsOversizeIncludingUnknownLength() throws Exception {
        start();
        var uploaded = send(request("/api/upload").header("X-File-Name","%D1%84%D0%B0%D0%B9%D0%BB.txt").POST(HttpRequest.BodyPublishers.ofString("hello")).build());
        assertEquals(201,uploaded.statusCode());
        try (var files = Files.list(temp)) { assertEquals("hello",Files.readString(files.findFirst().orElseThrow())); }
        assertEquals(413,send(request("/api/upload").header("X-File-Name","big.txt").POST(HttpRequest.BodyPublishers.ofString("x".repeat(17))).build()).statusCode());
        assertEquals(413,send(request("/api/upload").header("X-File-Name","big.txt").POST(HttpRequest.BodyPublishers.ofInputStream(() -> new java.io.ByteArrayInputStream(new byte[17]))).build()).statusCode());
        try (var files = Files.list(temp)) { assertEquals(1,files.count()); }
    }
    @Test void returnsDisabledActionAndMacOsErrors() throws Exception {
        executor = (command,timeout) -> { throw new java.io.IOException("Permission denied"); }; start();
        assertEquals(400,send(request("/api/actions/project").POST(HttpRequest.BodyPublishers.noBody()).build()).statusCode());
        var failure = send(request("/api/actions/workspace").POST(HttpRequest.BodyPublishers.noBody()).build());
        assertEquals(502,failure.statusCode()); assertTrue(failure.body().contains("Permission denied"));
    }
    @Test void doesNotQueueRepeatedActions() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        executor = (command,timeout) -> { executions.incrementAndGet(); entered.countDown(); if (!release.await(3,TimeUnit.SECONDS)) throw new java.io.IOException("test timeout"); };
        start();
        var first = client.sendAsync(request("/api/actions/lock").POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());
        try {
            assertTrue(entered.await(2,TimeUnit.SECONDS));
            assertEquals(409,send(request("/api/actions/lock").POST(HttpRequest.BodyPublishers.noBody()).build()).statusCode());
            assertEquals(200,send(request("/api/status").GET().build()).statusCode());
        } finally { release.countDown(); }
        assertEquals(200,first.get(3,TimeUnit.SECONDS).statusCode()); assertEquals(1,executions.get());
    }
}
