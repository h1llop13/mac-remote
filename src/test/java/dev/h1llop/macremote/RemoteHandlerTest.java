package dev.h1llop.macremote;

import com.sun.net.httpserver.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises the complete HTTP handler without requiring a network socket. */
class RemoteHandlerTest {
    @AfterEach void closeHandler() { if(handler!=null) handler.close(); }
    @TempDir Path temp;
    AtomicInteger executions = new AtomicInteger();
    RemoteHandler handler;
    void start(MacActions.Executor executor) throws Exception {
        Config config = MacActionsTest.config(temp,false,16);
        handler = new RemoteHandler(config,"test-token",new MacActions(config,executor),Set.of("127.0.0.1:8765"));
    }
    void start() throws Exception { start((command,timeout) -> executions.incrementAndGet()); }
    Exchange request(String method, String path) { return new Exchange(method,path); }
    Exchange send(Exchange x) throws Exception { handler.handle(x); return x; }
    @Test void servesActualAssetsAndNeverExposesConfig() throws Exception {
        start();
        for (String path : List.of("/","/app.js","/style.css")) {
            var x = send(request("GET",path)); assertEquals(200,x.status); assertFalse(x.output.toString(StandardCharsets.UTF_8).isBlank());
            assertNotNull(x.responseHeaders.getFirst("Content-Security-Policy"));
        }
        assertEquals(404,send(request("GET","/config.properties")).status);
        assertEquals(404,send(request("GET","/.access-token")).status);
    }
    @Test void requiresTokenOnEveryApiAndRejectsCrossSiteAndHost() throws Exception {
        start();
        for (String path : List.of("/api/status","/api/actions","/api/actions/lock","/api/upload","/api/live/start","/api/live/frame","/api/live/stop")) {
            var x = request("POST",path); x.requestHeaders.remove("Authorization"); assertEquals(401,send(x).status);
        }
        var wrong = request("GET","/api/status"); wrong.requestHeaders.set("Authorization","Bearer wrong"); assertEquals(401,send(wrong).status);
        var origin = request("POST","/api/actions/lock"); origin.requestHeaders.set("Origin","https://evil.example"); assertEquals(403,send(origin).status);
        var host = request("GET","/"); host.requestHeaders.set("Host","evil.example:8765"); assertEquals(403,send(host).status);
        var site = request("POST","/api/actions/lock"); site.requestHeaders.set("Sec-Fetch-Site","cross-site"); assertEquals(403,send(site).status);
        assertEquals(0,executions.get());
    }
    @Test void returnsStatusActionsAndGuardsMethods() throws Exception {
        start();
        var status = send(request("GET","/api/status")); assertEquals(200,status.status); assertTrue(status.text().contains("maxUploadBytes"));
        var actions = send(request("GET","/api/actions")); assertEquals(200,actions.status); assertTrue(actions.text().contains("\"enabled\":false"));
        var get = send(request("GET","/api/actions/lock")); assertEquals(405,get.status); assertEquals("POST",get.responseHeaders.getFirst("Allow"));
        assertEquals(404,send(request("POST","/api/actions/unknown")).status);
        assertEquals(400,send(request("POST","/api/actions/project")).status);
        assertEquals(200,send(request("POST","/api/actions/workspace")).status); assertEquals(2,executions.get());
    }
    @Test void handlesRawUploadLimitNamesAndContent() throws Exception {
        start();
        var upload = request("POST","/api/upload").body("hello"); upload.requestHeaders.set("X-File-Name","%D1%84%D0%B0%D0%B9%D0%BB.txt");
        assertEquals(201,send(upload).status);
        try (var files = Files.list(temp)) { Path file = files.findFirst().orElseThrow(); assertTrue(file.toString().endsWith("файл.txt")); assertEquals("hello",Files.readString(file)); }
        var tooLarge = request("POST","/api/upload").body("x".repeat(17)); tooLarge.requestHeaders.set("X-File-Name","large.txt");
        assertEquals(413,send(tooLarge).status);
        var declared = request("POST","/api/upload"); declared.requestHeaders.set("Content-Length","17");
        assertEquals(413,send(declared).status);
        var path = request("POST","/api/upload").body("x"); path.requestHeaders.set("X-File-Name","..%2fsecret");
        assertEquals(400,send(path).status);
        try (var files = Files.list(temp)) { assertEquals(1,files.count()); }
    }
    @Test void reportsExecutionFailureAndReleasesActionGate() throws Exception {
        start((command,timeout) -> { throw new IOException("macOS permission error"); });
        var first = send(request("POST","/api/actions/lock")); assertEquals(502,first.status); assertTrue(first.text().contains("macOS permission error"));
        assertEquals(502,send(request("POST","/api/actions/lock")).status);
    }
    @Test void serializesActionsButStillAnswersStatus() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        start((command,timeout) -> { executions.incrementAndGet(); entered.countDown(); if (!release.await(3,TimeUnit.SECONDS)) throw new IOException("test timeout"); });
        try (var worker = Executors.newSingleThreadExecutor()) {
            Future<Exchange> first = worker.submit(() -> send(request("POST","/api/actions/lock")));
            try {
                assertTrue(entered.await(2,TimeUnit.SECONDS));
                assertEquals(409,send(request("POST","/api/actions/lock")).status);
                assertEquals(200,send(request("GET","/api/status")).status);
            } finally { release.countDown(); }
            assertEquals(200,first.get(3,TimeUnit.SECONDS).status); assertEquals(1,executions.get());
        }
    }
    @Test void localOwnerCanGetQrAndRemotePhoneCanPairOnlyWithTheCode() throws Exception {
        Config config = MacActionsTest.config(temp,false,16);
        handler = new RemoteHandler(config,"test-token",new MacActions(config,(command,timeout) -> {}),
                Set.of("127.0.0.1:8765","192.168.1.25:8765"));
        var local = send(request("GET","/api/pairing")); assertEquals(200,local.status);
        var code = java.util.regex.Pattern.compile("\"code\":\"([0-9]{6})\"").matcher(local.text()); assertTrue(code.find());
        var remote = request("GET","/api/pairing"); remote.remote = new InetSocketAddress("192.168.1.99",50000);
        assertEquals(403,send(remote).status);
        var spoofed = request("GET","/api/pairing"); spoofed.requestHeaders.set("Host","192.168.1.25:8765");
        assertEquals(403,send(spoofed).status);
        var qr = send(request("GET","/api/pairing/qr?address=192.168.1.25%3A8765"));
        assertEquals(200,qr.status); assertEquals("image/svg+xml",qr.responseHeaders.getFirst("Content-Type"));
        assertEquals(400,send(request("GET","/api/pairing/qr?address=evil.example")).status);
        var phone = request("POST","/api/pair").body(code.group(1)); phone.requestHeaders.remove("Authorization");
        phone.remote = new InetSocketAddress("192.168.1.99",50000);
        assertEquals(200,send(phone).status); assertTrue(phone.text().contains("test-token"));
        assertEquals(410,send(request("POST","/api/pair").body(code.group(1))).status);
    }
    @Test void screenshotRequiresAuthAndIsNotStoredInUploads() throws Exception {
        start((command,timeout) -> Files.write(Path.of(command.get(5)),new byte[]{(byte)137,80,78,71,13,10,26,10,1}));
        var unauthorized = request("POST","/api/screenshot"); unauthorized.requestHeaders.remove("Authorization");
        assertEquals(401,send(unauthorized).status);
        assertEquals(405,send(request("GET","/api/screenshot")).status);
        var screenshot = send(request("POST","/api/screenshot")); assertEquals(200,screenshot.status);
        assertEquals("image/png",screenshot.responseHeaders.getFirst("Content-Type"));
        try (var files = Files.list(temp)) { assertEquals(0,files.count()); }
    }
    @Test void clipboardIsAuthenticatedBoundedAndPreservesText() throws Exception {
        Config config = MacActionsTest.config(temp,false,16);
        var commands = new ArrayList<List<String>>(); var copied = new String[1];
        String text = "  Привет\n'quotes' $(whoami)";
        var tools = new MacTools((command,input,limit) -> {
            commands.add(command);
            if (command.getFirst().endsWith("pbcopy")) copied[0] = new String(input,StandardCharsets.UTF_8);
            return text.getBytes(StandardCharsets.UTF_8);
        });
        handler = new RemoteHandler(config,"test-token",new MacActions(config,(command,timeout) -> {}),
                Set.of("127.0.0.1:8765"),new Pairing("test-token"),tools,new KeepAwake(() -> { throw new IOException("must not start"); }));
        var unauthorized = request("GET","/api/clipboard"); unauthorized.requestHeaders.remove("Authorization");
        assertEquals(401,send(unauthorized).status); assertTrue(commands.isEmpty());
        assertEquals(200,send(request("POST","/api/clipboard").body(text)).status); assertEquals(text,copied[0]);
        var clipboard = send(request("GET","/api/clipboard")); assertEquals(200,clipboard.status); assertTrue(clipboard.text().contains("Привет"));
        int calls = commands.size();
        assertEquals(413,send(request("POST","/api/clipboard").body("я".repeat(32769))).status);
        assertEquals(calls,commands.size());
        assertEquals(405,send(request("PUT","/api/clipboard")).status);
        handler.close();
    }
    @Test void awakeIsAuthenticatedIdempotentAndClearedBeforeSleepAndShutdown() throws Exception {
        Config config = MacActionsTest.config(temp,false,16);
        var process = new KeepAwakeTest.FakeProcess(); var awake = new KeepAwake(() -> process);
        var calls = new AtomicInteger();
        var actions = new MacActions(config,(command,timeout) -> { assertFalse(awake.active()); calls.incrementAndGet(); });
        var tools = new MacTools((command,input,limit) -> "Now drawing from 'Battery Power'\n 65%; discharging;".getBytes(StandardCharsets.UTF_8));
        handler = new RemoteHandler(config,"test-token",actions,Set.of("127.0.0.1:8765"),new Pairing("test-token"),tools,awake);
        var unauthorized = request("POST","/api/awake").body("on"); unauthorized.requestHeaders.remove("Authorization");
        assertEquals(401,send(unauthorized).status); assertFalse(awake.active());
        assertEquals(400,send(request("POST","/api/awake").body("toggle")).status);
        assertEquals(405,send(request("GET","/api/awake")).status);
        assertEquals(200,send(request("POST","/api/awake").body("on")).status); assertTrue(awake.active());
        assertEquals(200,send(request("POST","/api/awake").body("on")).status); assertEquals(0,process.stops);
        var status = send(request("GET","/api/status")); assertTrue(status.text().contains("\"keepAwake\":true"));
        assertTrue(status.text().contains("\"percent\":65"));
        assertEquals(200,send(request("POST","/api/actions/sleep")).status); assertFalse(awake.active()); assertEquals(1,calls.get());
        process.alive = true; awake.set(true); handler.close(); assertFalse(process.alive);
        assertEquals(502,send(request("POST","/api/awake").body("on")).status);
    }
    @Test void streamsOnlyToAuthorizedGuestAndStopsOnLock() throws Exception {
        var feed = new LiveScreenTest.Feed();
        var live = new LiveScreen((fast,guest) -> {
            assertFalse(fast);
            assertTrue(guest);
            return feed;
        });
        var config = MacActionsTest.config(temp,false,16);
        handler = new RemoteHandler(config,"test-token",new MacActions(config,(command,timeout)->{}),
                Set.of("127.0.0.1:8765"),new Pairing("test-token"),new MacTools(),new KeepAwake(),live);
        assertEquals(405,send(request("GET","/api/live/start")).status);
        assertEquals(400,send(request("POST","/api/live/start").body("bad")).status);
        String auth = "Bearer " + handler.invitations.redeem(handler.invitations.issue(12));
        var start = request("POST","/api/live/start").body("clear");
        start.requestHeaders.set("Authorization",auth);
        assertEquals(200,send(start).status);
        String id = start.text().split("\"")[3];
        feed.frame(42);
        var frame = request("POST","/api/live/frame");
        frame.requestHeaders.set("X-Live-Id",id);
        frame.requestHeaders.set("X-Live-After","0");
        assertEquals(410,send(frame).status);
        var mine = request("POST","/api/live/frame");
        mine.requestHeaders.set("Authorization",auth);
        mine.requestHeaders.set("X-Live-Id",id);
        mine.requestHeaders.set("X-Live-After","0");
        assertEquals(200,send(mine).status);
        assertEquals("image/jpeg",mine.responseHeaders.getFirst("Content-Type"));
        assertEquals("1",mine.responseHeaders.getFirst("X-Live-Sequence"));
        assertEquals(42,mine.output.toByteArray()[2]);
        assertEquals(200,send(request("POST","/api/actions/lock")).status);
        assertEquals(0,feed.closed.getCount());
    }
    static final class Exchange extends HttpExchange {
        final Headers requestHeaders = new Headers(), responseHeaders = new Headers();
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        final String method, path;
        InputStream input = InputStream.nullInputStream();
        int status = -1;
        InetSocketAddress remote = new InetSocketAddress("127.0.0.1",12345);
        Exchange(String method, String path) {
            this.method = method; this.path = path;
            requestHeaders.set("Host","127.0.0.1:8765"); requestHeaders.set("Authorization","Bearer test-token");
        }
        Exchange body(String body) { input = new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)); return this; }
        String text() { return output.toString(StandardCharsets.UTF_8); }
        @Override public Headers getRequestHeaders() { return requestHeaders; }
        @Override public Headers getResponseHeaders() { return responseHeaders; }
        @Override public URI getRequestURI() { return URI.create(path); }
        @Override public String getRequestMethod() { return method; }
        @Override public HttpContext getHttpContext() { return null; }
        @Override public void close() { }
        @Override public InputStream getRequestBody() { return input; }
        @Override public OutputStream getResponseBody() { return output; }
        @Override public void sendResponseHeaders(int code, long length) throws IOException {
            if (status != -1) throw new IOException("Headers already sent"); status = code;
        }
        @Override public InetSocketAddress getRemoteAddress() { return remote; }
        @Override public int getResponseCode() { return status; }
        @Override public InetSocketAddress getLocalAddress() { return new InetSocketAddress("127.0.0.1",8765); }
        @Override public String getProtocol() { return "HTTP/1.1"; }
        @Override public Object getAttribute(String name) { return null; }
        @Override public void setAttribute(String name, Object value) { }
        @Override public void setStreams(InputStream input, OutputStream output) { throw new UnsupportedOperationException(); }
        @Override public HttpPrincipal getPrincipal() { return null; }
    }
}
