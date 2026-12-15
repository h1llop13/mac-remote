package dev.h1llop.macremote;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("network")
class TelegramStartupTest {
    @TempDir Path temp;

    @Test void launchUsesSavedChatsAndRevocationStopsTheSessionWithoutRestart() throws Exception {
        var json = new ObjectMapper();
        var outbox = new LinkedBlockingQueue<URI>();
        var fake = new TelegramBot((token, method, fields) -> {
            assertEquals("sendMessage",method);
            assertEquals(12345L,fields.get("chat_id"));
            outbox.add(URI.create(json.valueToTree(fields).at("/reply_markup/inline_keyboard/0/0/url").asText()));
            return json.readTree("{\"ok\":true}");
        });
        String botToken = "123456:" + "a".repeat(35);
        new TelegramSettings(true,botToken, Map.of(12345L,"Test"),"").save(temp);
        int port;
        try (var socket = new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))) {
            port = socket.getLocalPort();
        }
        Files.writeString(temp.resolve("config.properties"),
                "server.host=127.0.0.1\nserver.port="+port+"\nupload.directory=uploads\n");
        try (var app = new AppRuntime(temp,(invites,addresses) ->
                    new TelegramNotifications(fake,invites,List.of("127.0.0.1")));
             var browser = HttpClient.newHttpClient()) {
            app.start();
            var link = outbox.poll(5,TimeUnit.SECONDS);
            assertNotNull(link);
            assertEquals(app.localUrl()+"/",link.resolve("/").toString());
            String key = link.getFragment().substring("invite=".length());
            var exchange = HttpRequest.newBuilder(link.resolve("/api/invite"))
                    .POST(HttpRequest.BodyPublishers.ofString(key)).build();
            var response = browser.send(exchange,HttpResponse.BodyHandlers.ofString());
            assertEquals(200,response.statusCode());
            String access = json.readTree(response.body()).get("token").asText();
            var commands = HttpRequest.newBuilder(link.resolve("/api/actions"))
                    .header("Authorization","Bearer "+access).GET().build();
            assertEquals(200,browser.send(commands,HttpResponse.BodyHandlers.discarding()).statusCode());
            app.saveTelegram(new TelegramSettings(false,botToken,Map.of(),""));
            assertEquals(401,browser.send(commands,HttpResponse.BodyHandlers.discarding()).statusCode());
            assertTrue(app.running());
            assertTrue(TelegramSettings.read(temp).recipients().isEmpty());
            assertTrue(outbox.isEmpty());
        }
    }
}
