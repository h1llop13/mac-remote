package dev.h1llop.macremote;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.net.*;
import java.nio.file.*;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

@Tag("network")
class SettingsApplyNetworkTest {
    @TempDir Path temp;
    @Test void failedPortChangeRestoresPreviousRunningServer() throws Exception {
        int port;
        try(var available=new java.net.ServerSocket(0)) { port=available.getLocalPort(); }
        Files.writeString(temp.resolve("config.properties"),"server.host=127.0.0.1\nserver.port="+port+"\nupload.directory=received\n");
        var occupied=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0); occupied.start();
        try(var app=new AppRuntime(temp)) {
            app.start();
            var store=new SettingsStore(app.configFile());
            store.save(Map.of("server.port",Integer.toString(occupied.getAddress().getPort())),store.read().revision());
            assertThrows(java.io.IOException.class,app::applySettings);
            assertTrue(app.running()); assertEquals(port,app.currentConfig().port());
            store.save(Map.of("server.port",Integer.toString(port)),store.read().revision());
            app.applySettings(); assertTrue(app.running());
        } finally { occupied.stop(0); }
    }
}
