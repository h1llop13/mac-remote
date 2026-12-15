package dev.h1llop.macremote;

import java.io.IOException;
import java.net.*;
import java.util.*;

final class TelegramNotifications {
    private final TelegramBot bot;
    private final Invitations invitations;
    private final List<String> addresses;
    private Thread worker;
    private volatile String status = "Отправок пока не было.";

    TelegramNotifications(TelegramBot bot, Invitations invitations, List<String> addresses) {
        this.bot = bot;
        this.invitations = invitations;
        this.addresses = addresses;
    }

    static List<String> localAddresses(Set<String> hosts) {
        var addresses = new ArrayList<String>();
        for (String host : hosts) {
            String ip = host.split(":")[0];
            if (!ip.matches("[0-9.]+")) continue;
            try {
                var address = InetAddress.getByName(ip);
                if (address instanceof Inet4Address && address.isSiteLocalAddress()) addresses.add(ip);
            } catch (UnknownHostException ignored) { }
        }
        Collections.sort(addresses);
        return List.copyOf(addresses);
    }

    private String selectAddress(String preferred) {
        if (!preferred.isEmpty()) return addresses.contains(preferred) ? preferred : null;
        if (addresses.size() == 1) return addresses.getFirst();
        for (String ip : addresses) {
            try {
                var network = NetworkInterface.getByInetAddress(InetAddress.getByName(ip));
                if (network != null && network.getName().equals("en0")) return ip;
            } catch (SocketException | UnknownHostException ignored) { }
        }
        return null;
    }

    synchronized boolean sending() { return worker != null && worker.isAlive(); }
    String status() { return status; }

    synchronized void change(TelegramSettings previous, TelegramSettings next) {
        if (worker != null) worker.interrupt();
        worker = null;
        invitations.retain(next.enabled() && next.token().equals(previous.token()) ? next.recipients().keySet() : Set.of());
        status = next.enabled() ? "Список сохранён." : "Уведомления выключены.";
    }

    synchronized void send(TelegramSettings prefs, int port) {
        if (!prefs.enabled() || (worker != null && worker.isAlive())) return;
        String address = selectAddress(prefs.address());
        if (address == null) {
            status = "Выбери доступный адрес домашнего Wi-Fi в настройках Telegram.";
            System.err.println(status);
            return;
        }
        status = "Отправляем приглашения…";
        worker = Thread.ofVirtual().unstarted(() -> deliver(prefs, "http://" + address + ":" + port + "/#invite="));
        worker.start();
    }

    private void deliver(TelegramSettings prefs, String prefix) {
        int sent = 0;
        String problem = "";
        for (long id : prefs.recipients().keySet()) {
            String key;
            synchronized (this) {
                if (worker != Thread.currentThread()) return;
                key = invitations.issue(id);
            }
            try {
                bot.send(prefs.token(), id, prefix + key);
                sent++;
            } catch (InterruptedException e) {
                invitations.cancel(id,key);
                Thread.currentThread().interrupt();
                return;
            } catch (IOException | RuntimeException e) {
                invitations.cancel(id,key);
                problem = e instanceof IOException ? e.getMessage() : "Ошибка Telegram.";
            }
        }
        synchronized (this) {
            if (worker != Thread.currentThread()) return;
            status = "Отправлено " + sent + " из " + prefs.recipients().size() + ". " + problem;
            System.out.println("Telegram. " + status);
            worker = null;
        }
    }
}
