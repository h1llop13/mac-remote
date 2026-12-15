package dev.h1llop.macremote;

import java.nio.file.Path;

public final class Main {
    private Main() { }
    public static void main(String[] args) {
        boolean desktop=Boolean.getBoolean("macremote.desktop");
        System.setProperty("apple.awt.UIElement","true");
        System.setProperty("sun.net.httpserver.nodelay","true");
        AppRuntime app=null;
        try {
            if(!System.getProperty("os.name").startsWith("Mac")) throw new IllegalStateException("Для запуска нужен macOS");
            Path directory=AppPaths.directory(desktop,Path.of(System.getProperty("user.home")),Path.of("."));
            AppPaths.prepare(directory);
            if(desktop) AppPaths.redirectLogs(directory);
            app=new AppRuntime(directory);
            AppRuntime runtime=app;
            Runtime.getRuntime().addShutdownHook(new Thread(runtime::close));
            MenuBar tray=MenuBar.install(app);
            if(tray!=null) Runtime.getRuntime().addShutdownHook(new Thread(tray::close));
            else if(desktop) throw new IllegalStateException("Строка меню недоступна в этой сессии macOS");
            try { app.start(); }
            catch(Exception failure) {
                if(tray==null) throw failure;
                MenuBar.showError("Сервер не запустился. Проверь порт и папку загрузок в настройках. "+failure.getMessage());
                SettingsWindow.open(app,tray::refresh);
                return;
            }
            if(tray!=null) tray.refresh();
            System.out.println("Остановка: меню Mac Remote или Ctrl+C. Настройки: "+app.configFile());
            try { AppRuntime.open(app.localUrl()); } catch(Exception e) { System.err.println("Открой пульт вручную: "+app.localUrl()); }
        } catch(Exception e) {
            if(app!=null) app.close();
            Throwable reason=e;
            while(reason.getCause()!=null) reason=reason.getCause();
            String message=reason instanceof java.net.BindException
                    ? "Порт уже занят. Останови старую версию пульта и запусти приложение снова."
                    : reason.getMessage()==null ? reason.getClass().getSimpleName() : reason.getMessage();
            if(desktop) MenuBar.showError("Не удалось запустить пульт: "+message);
            else { System.err.println("Не удалось запустить Mac Remote: "+e.getMessage()); System.exit(1); }
        }
    }
}
