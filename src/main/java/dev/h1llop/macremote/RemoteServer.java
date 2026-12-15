package dev.h1llop.macremote;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

final class RemoteServer implements AutoCloseable {
    private final HttpServer server;
    private final ExecutorService workers = Executors.newFixedThreadPool(8);
    private final Set<String> hosts;
    private final Pairing pairing;
    private final RemoteHandler handler;
    RemoteServer(Config config, String token, MacActions actions) throws IOException {
        pairing = new Pairing(token);
        server = HttpServer.create(new InetSocketAddress(config.host(), config.port()),16);
        try {
            hosts = localHosts(server.getAddress());
            handler = new RemoteHandler(config,token,actions,hosts,pairing);
            server.createContext("/",handler);
            server.setExecutor(workers);
        } catch (IOException | RuntimeException e) { server.stop(0); workers.shutdownNow(); throw e; }
    }
    void start() { server.start(); }
    int port() { return server.getAddress().getPort(); }
    Set<String> hosts() { return Set.copyOf(hosts); }
    Invitations invitations() { return handler.invitations; }
    String pairingCode() { return pairing.current().value(); }
    private static Set<String> localHosts(InetSocketAddress bound) throws SocketException {
        int port = bound.getPort();
        Set<String> names = new HashSet<>(Set.of("localhost:"+port,"127.0.0.1:"+port));
        if (bound.getAddress().isLoopbackAddress()) return names;
        for (var network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!network.isUp()) continue;
            for (var address : Collections.list(network.getInetAddresses())) {
                if (address instanceof Inet4Address) names.add(address.getHostAddress()+":"+port);
            }
        }
        return names;
    }
    @Override public void close() { server.stop(1); workers.shutdownNow(); handler.close(); }
}
