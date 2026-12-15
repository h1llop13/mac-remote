package dev.h1llop.macremote;

import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

final class TelegramBot {
    @FunctionalInterface interface Transport {
        JsonNode post(String token, String method, Map<String,Object> fields) throws IOException, InterruptedException;
    }
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Transport transport;
    TelegramBot() { this(TelegramBot::post); }
    TelegramBot(Transport transport) { this.transport = transport; }

    private static JsonNode post(String token, String method, Map<String,Object> fields) throws IOException, InterruptedException {
        TelegramSettings.validateToken(token);
        var request = HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot"+token+"/"+method))
                .timeout(Duration.ofSeconds(12)).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.encode(fields))).build();
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build()) {
            var response = client.send(request,HttpResponse.BodyHandlers.ofByteArray());
            JsonNode data = JSON.readTree(response.body());
            if (!data.isObject() || !data.path("ok").isBoolean()) throw new IOException();
            return data;
        } catch (IOException | RuntimeException e) {
            // HTTP exceptions can contain the bot token in the URL.
            throw new IOException("Не удалось связаться с Telegram. Проверь интернет.");
        }
    }

    private static JsonNode checked(JsonNode data) throws IOException {
        if (data.path("ok").asBoolean()) return data.path("result");
        throw new IOException(switch (data.path("error_code").asInt()) {
            case 401,404 -> "Telegram отклонил токен. Проверь его у @BotFather.";
            case 403 -> "Пользователь запретил сообщения от бота.";
            case 409 -> "Бот уже используется другим приложением. Создай отдельного бота.";
            case 429 -> "Telegram ограничил запросы. Повтори позже.";
            default -> "Telegram отклонил запрос. Проверь бота и личный чат.";
        });
    }

    Map<Long,String> discover(String token) throws IOException, InterruptedException {
        TelegramSettings.validateToken(token);
        var updates = checked(transport.post(token,"getUpdates",Map.of("timeout",0,"limit",100)));
        if (!updates.isArray()) throw new IOException("Не удалось получить список пользователей.");
        var found = new TreeMap<Long,String>();
        for (var update : updates) {
            var msg = update.path("message");
            var user = msg.path("from");
            var chat = msg.path("chat");
            long id = user.path("id").asLong();
            if (id <= 0 || !chat.path("type").asText().equals("private") || chat.path("id").asLong() != id
                    || user.path("is_bot").asBoolean() || !msg.path("text").asText().strip().equals("/start")) continue;
            String name = (user.path("first_name").asText("") + " " + user.path("last_name").asText("")).strip();
            if (user.hasNonNull("username")) name += " @" + user.get("username").asText();
            found.put(id,name.replaceAll("[\\p{Cc}\\p{Cf}<>]","").strip());
        }
        return found;
    }

    void send(String token, long chat, String url) throws IOException, InterruptedException {
        if (chat <= 0) throw new IllegalArgumentException("Нужен личный чат.");
        String text = "Mac Remote запущен. Подключись к Wi-Fi этого Mac. Ссылка действует один раз в течение 10 минут. Не пересылай её.";
        var fields = new LinkedHashMap<String,Object>();
        fields.put("chat_id",chat);
        fields.put("text",text);
        fields.put("protect_content",true);
        fields.put("link_preview_options",Map.of("is_disabled",true));
        fields.put("reply_markup",Map.of("inline_keyboard",List.of(List.of(Map.of("text","Открыть пульт","url",url)))));
        JsonNode result = transport.post(token,"sendMessage",fields);
        if (!result.path("ok").asBoolean() && result.path("error_code").asInt()==400
                && result.path("description").asText().toLowerCase(Locale.ROOT).contains("url")) {
            fields.remove("reply_markup");
            fields.put("text",text+"\n"+url);
            result = transport.post(token,"sendMessage",fields);
        }
        checked(result);
    }
}
