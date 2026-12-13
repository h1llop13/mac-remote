package dev.h1llop.macremote;

import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class ProjectMonitorTest {
    @Test void missingConfigurationDoesNotProbeOrInventAStatus() throws Exception {
        var disabled=new ProjectMonitor(MacActionsTest.config(Path.of("."),false,100),uri -> fail("Must not probe"));
        assertEquals("disabled",disabled.read().get("state"));
        var unchecked=new ProjectMonitor(MacActionsTest.config(Path.of("."),true,100),uri -> fail("Must not probe"));
        assertEquals("unchecked",unchecked.read().get("state"));
    }
    @Test void reportsHttpResultsAndNetworkFailureWithoutClaimingAProcessWasKilled() throws Exception {
        var config=MacActionsTest.projectConfig(Path.of("."));
        assertEquals("running",new ProjectMonitor(config,uri -> 204).read().get("state"));
        var unauthorized=new ProjectMonitor(config,uri -> 401).read();
        assertEquals("unavailable",unauthorized.get("state")); assertTrue(unauthorized.get("message").toString().contains("401"));
        assertEquals("unavailable",new ProjectMonitor(config,uri -> { throw new IOException(); }).read().get("state"));
    }
}
