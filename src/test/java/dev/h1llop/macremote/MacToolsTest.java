package dev.h1llop.macremote;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;

class MacToolsTest {
    static Stream<Arguments> batteries() {
        return Stream.of(
                Arguments.of("Battery Power",51,"discharging","discharging",false),
                Arguments.of("AC Power",42,"charging","charging",true),
                Arguments.of("AC Power",100,"charged","charged",true),
                Arguments.of("AC Power",80,"not charging","not-charging",true),
                Arguments.of("AC Power",51,"discharging","discharging",true));
    }
    @ParameterizedTest @MethodSource("batteries")
    void parsesBatteryAndPowerIndependently(String source, int percent, String status, String state, boolean pluggedIn) {
        var battery = MacTools.parseBattery("Now drawing from '"+source+"'\n -InternalBattery-0\t"+percent+"%; "+status+"; 4:52 remaining present: true");
        assertEquals(true,battery.get("available")); assertEquals(percent,battery.get("percent"));
        assertEquals(state,battery.get("state")); assertEquals(pluggedIn,battery.get("pluggedIn"));
    }
    @Test void noBatteryOrUnknownOutputDoesNotInventACharge() {
        assertEquals(false,MacTools.parseBattery("Now drawing from 'AC Power'").get("available"));
        assertEquals(false,MacTools.parseBattery("Battery 150%; charging;").get("available"));
        assertNull(MacTools.parseBattery("Battery 50%; charged;").get("pluggedIn"));
    }
    @Test void preservesUnicodeWhitespaceAndDoesNotInterpretTextAsShellCommands() throws Exception {
        String text = "  Привет 👋\n$(whoami); 'quotes'\n";
        var commands = new ArrayList<List<String>>();
        var tools = new MacTools((command,input,limit) -> {
            commands.add(command);
            if (command.getFirst().endsWith("pbcopy")) assertEquals(text,new String(input,StandardCharsets.UTF_8));
            return text.getBytes(StandardCharsets.UTF_8);
        });
        tools.clipboard(text.getBytes(StandardCharsets.UTF_8)); assertEquals(text,tools.clipboard());
        assertEquals(List.of(List.of("/usr/bin/pbcopy"),List.of("/usr/bin/pbpaste","-Prefer","txt")),commands);
    }
    @Test void rejectsOversizeInputBeforeStartingNativeCommand() {
        var tools = new MacTools((command,input,limit) -> { fail("Must not execute"); return null; });
        assertThrows(IllegalArgumentException.class,() -> tools.clipboard(new byte[MacTools.TEXT_LIMIT+1]));
    }
    @Test void batteryFailureLeavesOtherStatusAvailable() {
        var tools = new MacTools((command,input,limit) -> { throw new IOException("not supported"); });
        assertEquals(false,tools.battery().get("available"));
    }
    @Test void nativeRunnerHandlesPipesLimitsAndFailuresWithoutUsingTheRealClipboard() throws Exception {
        byte[] text = "Текст\n".repeat(5000).getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(text,MacTools.runProcess(List.of("/bin/cat"),text,MacTools.TEXT_LIMIT));
        assertThrows(IOException.class,() -> MacTools.runProcess(List.of("/usr/bin/printf","12345"),new byte[0],4));
        assertThrows(IOException.class,() -> MacTools.runProcess(List.of("/usr/bin/false"),new byte[0],4));
    }
    @Test void nativeRunnerTimesOutAndStopsItsProcess() {
        long start = System.nanoTime();
        assertThrows(IOException.class,() -> MacTools.runProcess(List.of("/bin/sleep","20"),new byte[0],4));
        assertTrue(java.time.Duration.ofNanos(System.nanoTime()-start).toSeconds() < 8);
    }
}
