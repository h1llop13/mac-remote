package dev.h1llop.macremote;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;

final class AppPaths {
    private AppPaths() { }
    static Path directory(boolean desktop, Path home, Path working) {
        return (desktop ? home.resolve("Library/Application Support/MacRemote") : working).toAbsolutePath().normalize();
    }
    static void prepare(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path config=directory.resolve("config.properties");
        if (!Files.exists(config)) {
            try(var source=AppPaths.class.getResourceAsStream("/config.example.properties")) {
                if(source==null) throw new IOException("Не найден пример настроек в сборке");
                Files.copy(source,config);
            }
        }
    }
    static void redirectLogs(Path directory) throws IOException {
        Path log=directory.resolve("server.log");
        if(Files.exists(log) && Files.size(log)>2*1024*1024)
            Files.move(log,directory.resolve("server.log.1"),StandardCopyOption.REPLACE_EXISTING);
        if(!Files.exists(log)) Files.createFile(log,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.setPosixFilePermissions(log,PosixFilePermissions.fromString("rw-------"));
        var output=new PrintStream(Files.newOutputStream(log,StandardOpenOption.APPEND),true,java.nio.charset.StandardCharsets.UTF_8);
        System.setOut(output); System.setErr(output);
    }
}
