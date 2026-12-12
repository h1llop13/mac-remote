package dev.h1llop.macremote;

import java.security.SecureRandom;
import java.time.*;
import java.util.Locale;

/** A short code is used once to obtain the existing long-lived access token. */
final class Pairing {
    static final class Rejected extends RuntimeException {
        final int status;
        Rejected(int status, String message) { super(message); this.status = status; }
    }
    record Code(String value, Instant expiresAt) { }
    private final String token;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private Code code;
    private int failures;
    private Instant blockedUntil = Instant.MIN;

    Pairing(String token) { this(token, Clock.systemUTC()); }
    Pairing(String token, Clock clock) { this.token = token; this.clock = clock; }

    synchronized Code current() {
        if (code == null || !clock.instant().isBefore(code.expiresAt())) renew();
        return code;
    }
    synchronized Code renew() {
        // Refreshing the local page does not reset a brute-force cooldown.
        code = new Code(String.format(Locale.ROOT,"%06d", random.nextInt(1_000_000)), clock.instant().plusSeconds(600));
        return code;
    }
    synchronized String connect(String entered) {
        Instant now = clock.instant();
        if (now.isBefore(blockedUntil)) throw new Rejected(429,"Слишком много попыток. Подожди минуту");
        if (code == null || !now.isBefore(code.expiresAt()))
            throw new Rejected(410,"Код истёк или уже использован. Обнови код на странице Mac");
        if (!code.value().equals(entered)) {
            if (++failures >= 5) { blockedUntil = now.plusSeconds(60); failures = 0; throw new Rejected(429,"Слишком много попыток. Подожди минуту"); }
            throw new Rejected(400,"Неверный код. Введи 6 цифр со страницы Mac");
        }
        code = null; failures = 0;
        return token;
    }
}
