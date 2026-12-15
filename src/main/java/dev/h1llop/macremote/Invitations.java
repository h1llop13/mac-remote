package dev.h1llop.macremote;

import java.security.SecureRandom;
import java.time.*;
import java.util.*;

/** One invitation and one current session per private chat, scoped to this server. */
final class Invitations {
    private record Ticket(String key, Instant expires) { }
    private final Map<Long,Ticket> tickets = new HashMap<>();
    private final Map<Long,String> sessions = new HashMap<>();
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    Invitations(Clock clock) { this.clock = clock; }

    private String secret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    synchronized String issue(long recipient) {
        String key = secret();
        tickets.put(recipient, new Ticket(key, clock.instant().plusSeconds(600)));
        return key;
    }

    synchronized String redeem(String key) {
        var entries = tickets.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            if (!clock.instant().isBefore(entry.getValue().expires())) {
                entries.remove();
            } else if (entry.getValue().key().equals(key)) {
                String session = "tg." + secret();
                sessions.put(entry.getKey(), session);
                entries.remove();
                return session;
            }
        }
        throw new Pairing.Rejected(410, "Ссылка истекла или уже использована. Запроси новую ссылку на Mac.");
    }

    synchronized boolean accepts(String token) {
        return token.startsWith("tg.") && sessions.containsValue(token);
    }

    synchronized void retain(Set<Long> recipients) {
        tickets.keySet().retainAll(recipients);
        sessions.keySet().retainAll(recipients);
    }

    synchronized void cancel(long recipient, String key) {
        tickets.computeIfPresent(recipient, (id, ticket) -> ticket.key().equals(key) ? null : ticket);
    }
}
