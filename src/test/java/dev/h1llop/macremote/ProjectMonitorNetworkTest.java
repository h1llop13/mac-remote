package dev.h1llop.macremote;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.net.*;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

@Tag("network")
class ProjectMonitorNetworkTest {
    @TempDir Path temp;
    @Test void probesHttpStatusWithoutFollowingRedirects() throws Exception {
        var health=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        health.createContext("/ok",x -> { x.sendResponseHeaders(204,-1); x.close(); });
        health.createContext("/redirect",x -> { x.getResponseHeaders().set("Location","/ok"); x.sendResponseHeaders(302,-1); x.close(); });
        health.start();
        try {
            for(String route:List.of("/ok","/redirect")) {
                var config=new Config("127.0.0.1",0,List.of("Safari"),true,"Start",temp,100,2,"Stop",
                        URI.create("http://127.0.0.1:"+health.getAddress().getPort()+route),20,1024);
                try(var monitor=new ProjectMonitor(config)) {
                    assertEquals(route.equals("/ok") ? "running" : "unavailable",monitor.read().get("state"));
                }
            }
        } finally { health.stop(0); }
    }
}
