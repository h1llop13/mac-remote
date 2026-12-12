package dev.h1llop.macremote;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;

final class SystemStatus {
    private SystemStatus() { }
    static Map<String,Object> read(Path directory) throws IOException {
        Map<String,Object> info = new LinkedHashMap<>();
        info.put("system",System.getProperty("os.name") + " " + System.getProperty("os.version"));
        info.put("processors",Runtime.getRuntime().availableProcessors());
        info.put("serverUptimeSeconds",ManagementFactory.getRuntimeMXBean().getUptime()/1000);
        info.put("diskFreeBytes",Files.getFileStore(directory).getUsableSpace());
        var bean = ManagementFactory.getOperatingSystemMXBean();
        if (bean instanceof com.sun.management.OperatingSystemMXBean os) {
            double load = os.getCpuLoad();
            info.put("cpuPercent",load < 0 ? null : Math.round(load*100));
            info.put("memoryTotalBytes",os.getTotalMemorySize());
            info.put("memoryUsedBytes",os.getTotalMemorySize()-os.getFreeMemorySize());
        }
        return info;
    }
}
