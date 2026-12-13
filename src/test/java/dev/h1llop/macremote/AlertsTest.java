package dev.h1llop.macremote;

import org.junit.jupiter.api.Test;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AlertsTest {
    @Test void warnsOnLowBatteryDiskAndProjectFailure() {
        var alerts=Alerts.create(MacActionsTest.projectConfig(Path.of(".")),Map.of("diskFreeBytes",1024L),
                Map.of("available",true,"percent",20,"pluggedIn",false),Map.of("state","unavailable","message","HTTP 503"));
        assertEquals(Set.of("low-battery","low-disk","project-unavailable"),alerts.stream().map(a -> a.get("id")).collect(java.util.stream.Collectors.toSet()));
    }
    @Test void missingDataAndChargingDoNotInventWarnings() {
        var config=MacActionsTest.projectConfig(Path.of("."));
        assertTrue(Alerts.create(config,Map.of(),Map.of("available",false),Map.of("state","unchecked")).isEmpty());
        assertTrue(Alerts.create(config,Map.of("diskFreeBytes",config.lowDiskBytes()),
                Map.of("available",true,"percent",10,"pluggedIn",true),Map.of("state","running")).isEmpty());
    }
}
