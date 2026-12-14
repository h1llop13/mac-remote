package dev.h1llop.macremote;

import java.awt.*;
import java.awt.image.BufferedImage;
import javax.swing.JOptionPane;

final class MenuBar implements AutoCloseable {
    private final TrayIcon icon;
    private final Runnable refresh;
    private MenuBar(TrayIcon icon,Runnable refresh) { this.icon=icon; this.refresh=refresh; }
    void refresh() { if(EventQueue.isDispatchThread()) refresh.run(); else EventQueue.invokeLater(refresh); }
    static MenuBar install(AppRuntime app) throws Exception {
        if(GraphicsEnvironment.isHeadless() || !SystemTray.isSupported()) return null;
        MenuBar[] result=new MenuBar[1];
        EventQueue.invokeAndWait(() -> {
            var menu=new PopupMenu();
            var state=new MenuItem("Пульт запущен"); state.setEnabled(false); menu.add(state);
            var open=new MenuItem("Открыть пульт / QR-код");
            var toggle=new MenuItem("Запустить сервер");
            Runnable refresh=() -> {
                state.setLabel(app.running() ? "Пульт запущен" : "Сервер остановлен");
                toggle.setLabel(app.running() ? "Остановить сервер" : "Запустить сервер");
                open.setEnabled(app.running()); toggle.setEnabled(true);
            };
            open.addActionListener(event -> background(() -> AppRuntime.open(app.localUrl()))); menu.add(open);
            var settings=new MenuItem("Настройки…");
            settings.addActionListener(event -> SettingsWindow.open(app,refresh)); menu.add(settings);
            var uploads=new MenuItem("Папка загрузок");
            uploads.addActionListener(event -> background(() -> AppRuntime.open(app.uploadDirectory().toString()))); menu.add(uploads);
            var logs=new MenuItem("Открыть журнал");
            logs.setEnabled(java.nio.file.Files.exists(app.logFile()));
            logs.addActionListener(event -> background(() -> AppRuntime.open(app.logFile().toString()))); menu.add(logs);
            menu.addSeparator();
            toggle.addActionListener(event -> {
                toggle.setEnabled(false);
                Thread.startVirtualThread(() -> {
                    try { if(app.running()) app.stop(); else app.start(); }
                    catch(Exception e) { showError(e.getMessage()); }
                    finally { EventQueue.invokeLater(refresh); }
                });
            }); menu.add(toggle);
            var quit=new MenuItem("Завершить Mac Remote"); quit.addActionListener(event -> System.exit(0)); menu.add(quit);
            var image=new BufferedImage(32,32,BufferedImage.TYPE_INT_ARGB);
            var graphics=image.createGraphics();
            graphics.setColor(Color.GRAY); graphics.setStroke(new BasicStroke(3));
            graphics.drawRoundRect(3,5,26,18,4,4); graphics.drawLine(16,23,16,28); graphics.drawLine(10,28,22,28); graphics.dispose();
            var tray=new TrayIcon(image,"Mac Remote",menu); tray.setImageAutoSize(true);
            try { SystemTray.getSystemTray().add(tray); result[0]=new MenuBar(tray,refresh); refresh.run(); }
            catch(AWTException e) { throw new IllegalStateException("Не удалось добавить значок в строку меню",e); }
        });
        return result[0];
    }
    @FunctionalInterface interface Operation { void run() throws Exception; }
    private static void background(Operation action) {
        Thread.startVirtualThread(() -> { try { action.run(); } catch(Exception e) { showError(e.getMessage()); } });
    }
    static void showError(String message) {
        System.err.println(message);
        if(!GraphicsEnvironment.isHeadless()) EventQueue.invokeLater(() ->
                JOptionPane.showMessageDialog(null,message,"Mac Remote",JOptionPane.ERROR_MESSAGE));
    }
    @Override public void close() { EventQueue.invokeLater(() -> SystemTray.getSystemTray().remove(icon)); }
}
