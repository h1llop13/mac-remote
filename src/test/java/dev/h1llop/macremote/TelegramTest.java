package dev.h1llop.macremote;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class TelegramTest {
    private static final String BOT = "123456:" + "x".repeat(35);
    private static final ObjectMapper json = new ObjectMapper();
    @TempDir Path temp;

    @Test void onlyPersonalStartMessagesAreListedAndDuplicatesAreMerged() throws Exception {
        var bot = new TelegramBot((token,method,fields) -> {
            assertEquals("getUpdates",method);
            return json.readTree("""
              {"ok":true,"result":[
                {"message":{"text":"/start","chat":{"id":9876543210,"type":"private"},"from":{"id":9876543210,"first_name":"Old"}}},
                {"message":{"text":"/start","chat":{"id":9876543210,"type":"private"},"from":{"id":9876543210,"first_name":"Анна","username":"anna"}}},
                {"message":{"text":"/start","chat":{"id":-3,"type":"group"},"from":{"id":7}}},
                {"message":{"text":"/start","chat":{"id":5,"type":"private"},"from":{"id":6}}},
                {"message":{"text":"hi","chat":{"id":7,"type":"private"},"from":{"id":7}}},
                {"message":{"text":"/start","chat":{"id":8,"type":"private"},"from":{"id":8,"is_bot":true}}}
              ]}
              """);
        });
        var found = bot.discover(BOT);
        assertEquals(Set.of(9876543210L),found.keySet());
        assertTrue(found.get(9876543210L).contains("@anna"));
    }

    @Test void settingsArePrivateAndSeparateFromTheGeneralConfig() throws Exception {
        try(var app = new AppRuntime(temp)) {
            assertFalse(app.telegram().enabled());
            var settings = new TelegramSettings(true,BOT,Map.of(12L,"Андрей"),"192.168.1.5");
            app.saveTelegram(settings);
            assertEquals(settings, TelegramSettings.read(temp));
            assertEquals(PosixFilePermissions.fromString("rw-------"),Files.getPosixFilePermissions(temp.resolve(TelegramSettings.FILE)));
            assertFalse(settings.toString().contains(BOT));
            assertFalse(Files.readString(app.configFile()).contains(BOT));
            assertFalse(app.running());
        }
        assertThrows(IllegalArgumentException.class, () -> new TelegramSettings(true,BOT,Map.of(),""));
        assertThrows(IllegalArgumentException.class, () -> new TelegramSettings(true,BOT,Map.of(-1L,"group"),""));
        assertThrows(IllegalArgumentException.class, () -> TelegramSettings.validateToken(BOT+"/getMe"));
    }

    @Test void invitationExpiresOnceAndSessionIsRevokedPerRecipient() {
        var clock = new PairingTest.TestClock();
        var invites = new Invitations(clock);
        String old = invites.issue(1);
        String key = invites.issue(1);
        assertThrows(Pairing.Rejected.class, () -> invites.redeem(old));
        String first = invites.redeem(key);
        assertThrows(Pairing.Rejected.class, () -> invites.redeem(key));
        String second = invites.redeem(invites.issue(2));
        String stale = invites.issue(3);
        clock.advance(600);
        assertThrows(Pairing.Rejected.class, () -> invites.redeem(stale));
        String pending = invites.issue(1);
        invites.retain(Set.of(2L));
        assertThrows(Pairing.Rejected.class, () -> invites.redeem(pending));
        assertFalse(invites.accepts(first));
        assertTrue(invites.accepts(second));
        assertFalse(invites.accepts(key));
        String fresh = invites.redeem(invites.issue(2));
        assertFalse(invites.accepts(second));
        assertTrue(invites.accepts(fresh));
    }

    @Test void disabledAndLocalOnlyModesDoNotSend() {
        assertEquals(List.of("192.168.2.9"), TelegramNotifications.localAddresses(Set.of(
                "127.0.0.1:8765","localhost:8765","192.168.2.9:8765","8.8.8.8:8765")));
        var bot = new TelegramBot((token,method,fields) -> fail("Should not send"));
        var notify = new TelegramNotifications(bot,new Invitations(java.time.Clock.systemUTC()), List.of());
        notify.send(TelegramSettings.OFF,8765);
        notify.send(new TelegramSettings(true,BOT,Map.of(1L,"test"),""),8765);
        assertFalse(notify.sending());
        assertTrue(notify.status().contains("Wi-Fi"));
    }

    @Test void independentDeliveryRevokesFailedInvitationsAndAllowsRemoval() throws Exception {
        var payloads = new ConcurrentHashMap<Long,JsonNode>();
        var bot = new TelegramBot((token,method,fields) -> {
            long chat = (long)fields.get("chat_id");
            payloads.put(chat,json.readTree(Json.encode(fields)));
            if (chat==3) throw new IOException("offline");
            return json.readTree("{\"ok\":true}");
        });
        var invites = new Invitations(new PairingTest.TestClock());
        var notify = new TelegramNotifications(bot,invites,List.of("192.168.1.2"));
        var prefs = new TelegramSettings(true,BOT,Map.of(1L,"A",2L,"B",3L,"C"),"");
        notify.send(prefs,9000);
        long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while (notify.sending() && System.nanoTime()<deadline) Thread.sleep(5);
        assertFalse(notify.sending());
        assertEquals(prefs.recipients().keySet(),payloads.keySet());
        var keys = new HashMap<Long,String>();
        for (var entry : payloads.entrySet()) {
            var fields = entry.getValue();
            assertTrue(fields.path("protect_content").asBoolean());
            assertTrue(fields.at("/link_preview_options/is_disabled").asBoolean());
            String url = fields.at("/reply_markup/inline_keyboard/0/0/url").asText();
            assertTrue(url.startsWith("http://192.168.1.2:9000/#invite="));
            assertFalse(fields.toString().contains(BOT));
            keys.put(entry.getKey(),url.split("=")[1]);
        }
        assertEquals(3,new HashSet<>(keys.values()).size());
        assertThrows(Pairing.Rejected.class, () -> invites.redeem(keys.get(3L)));
        String session = invites.redeem(keys.get(1L));
        notify.change(prefs,new TelegramSettings(true,BOT,Map.of(2L,"B"),""));
        assertFalse(invites.accepts(session));
        assertTrue(invites.accepts(invites.redeem(keys.get(2L))));
        notify.change(prefs,TelegramSettings.OFF);
    }

    @Test void telegramCanRejectButtonAndReceivePlainLinkInstead() throws Exception {
        var calls = new ArrayList<Map<String,Object>>();
        var bot = new TelegramBot((token,method,fields) -> {
            calls.add(Map.copyOf(fields));
            return json.readTree(calls.size()==1 ?
                    "{\"ok\":false,\"error_code\":400,\"description\":\"BUTTON_URL_INVALID\"}" : "{\"ok\":true}");
        });
        String url = "http://192.168.1.2:8765/#invite=example";
        bot.send(BOT,1,url);
        assertEquals(2,calls.size());
        assertFalse(calls.getLast().containsKey("reply_markup"));
        assertTrue(calls.getLast().get("text").toString().contains(url));
    }
}
