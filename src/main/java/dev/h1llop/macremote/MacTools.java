package dev.h1llop.macremote;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/** Small native commands with bounded input/output and a five-second timeout. */
final class MacTools {
    static final int TEXT_LIMIT = 64 * 1024;
    @FunctionalInterface interface Runner {
        byte[] run(List<String> command, byte[] input, int outputLimit) throws IOException, InterruptedException;
    }
    private final Runner runner;
    MacTools() { this(MacTools::runProcess); }
    MacTools(Runner runner) { this.runner = runner; }

    String clipboard() throws IOException, InterruptedException {
        return new String(runner.run(List.of("/usr/bin/pbpaste","-Prefer","txt"),new byte[0],TEXT_LIMIT),StandardCharsets.UTF_8);
    }
    void clipboard(byte[] text) throws IOException, InterruptedException {
        if (text.length > TEXT_LIMIT) throw new IllegalArgumentException("Текст превышает 64 КБ");
        runner.run(List.of("/usr/bin/pbcopy"),text,1024);
    }
    Map<String,Object> battery() {
        try {
            return parseBattery(new String(runner.run(List.of("/usr/bin/pmset","-g","batt"),new byte[0],8192),StandardCharsets.UTF_8));
        } catch (IOException e) {
            return Map.of("available",false,"message","Данные батареи недоступны");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Map.of("available",false,"message","Чтение батареи прервано");
        }
    }
    static Map<String,Object> parseBattery(String output) {
        var percentage = Pattern.compile("\\b(\\d{1,3})%;").matcher(output);
        if (!percentage.find()) return Map.of("available",false,"message","Батарея не обнаружена");
        int percent = Integer.parseInt(percentage.group(1));
        if (percent > 100) return Map.of("available",false,"message","Данные батареи недоступны");
        String text = output.toLowerCase(Locale.ROOT);
        String state = text.contains("discharging") ? "discharging" : text.contains("not charging") ? "not-charging"
                : text.contains("charging") ? "charging" : text.contains("charged") ? "charged" : "unknown";
        Map<String,Object> battery = new LinkedHashMap<>();
        battery.put("available",true); battery.put("percent",percent); battery.put("state",state);
        Boolean pluggedIn = null;
        if (text.contains("'ac power'")) pluggedIn = Boolean.TRUE;
        else if (text.contains("'battery power'")) pluggedIn = Boolean.FALSE;
        battery.put("pluggedIn",pluggedIn);
        return battery;
    }
    static byte[] runProcess(List<String> command, byte[] input, int limit) throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().put("LC_ALL","en_US.UTF-8");
        Process process = builder.start();
        ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor();
        Future<byte[]> result = worker.submit(() -> {
            try (var stdin = process.getOutputStream()) { stdin.write(input); }
            byte[] output;
            try (var stdout = process.getInputStream()) { output = stdout.readNBytes(limit+1); }
            if (output.length > limit) throw new IOException("Текст или ответ команды слишком большой (для буфера максимум 64 КБ)");
            if (process.waitFor() != 0) throw new IOException("Не удалось выполнить команду macOS");
            return output;
        });
        try {
            return result.get(5,TimeUnit.SECONDS);
        } catch (TimeoutException e) { throw new IOException("macOS не ответила за 5 секунд");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) throw io;
            throw new IOException("Не удалось прочитать ответ macOS",e.getCause());
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            result.cancel(true); worker.shutdownNow();
        }
    }
}
