package dev.h1llop.macremote;

import java.awt.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.ExecutionException;
import javax.swing.*;

/** Local native UI. No HTTP endpoint can read or change these settings. */
final class SettingsWindow extends JFrame {
    private static SettingsWindow current;
    private final AppRuntime app;
    private final SettingsStore store;
    private final Runnable refreshed;
    private SettingsStore.Snapshot snapshot;
    private final Map<String,JTextField> texts=new LinkedHashMap<>();
    private final Map<String,JTextField> numbers=new LinkedHashMap<>();
    private final List<JComponent> controls=new ArrayList<>();
    private final JTextArea apps=new JTextArea(8,35);
    private final JCheckBox project=new JCheckBox("Включить управление проектом");
    private final JComboBox<HostChoice> host=new JComboBox<>();
    private final JTextArea status=new JTextArea(3,50);
    private final JButton save=new JButton("Сохранить");
    private final JButton apply=new JButton("Сохранить и применить");
    private final JButton reload=new JButton("Перечитать");
    private record HostChoice(String value,String label) { @Override public String toString() { return label; } }

    static void open(AppRuntime app, Runnable refreshed) {
        if(!EventQueue.isDispatchThread()) { EventQueue.invokeLater(() -> open(app,refreshed)); return; }
        if(current!=null && current.isDisplayable()) { current.setVisible(true); current.toFront(); return; }
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            current=new SettingsWindow(app,refreshed);
            current.setVisible(true);
        } catch(Exception e) { MenuBar.showError("Не удалось открыть настройки: "+e.getMessage()); }
    }
    private SettingsWindow(AppRuntime app,Runnable refreshed) throws Exception {
        super("Mac Remote — настройки");
        this.app=app; this.refreshed=refreshed; this.store=new SettingsStore(app.configFile());
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(690,590)); setSize(760,670); setLocationRelativeTo(null);
        var tabs=new JTabbedPane();
        JPanel applications=page("Открывай нужные приложения одной кнопкой с iPhone.");
        applications.add(new JLabel("Приложения рабочего окружения — по одному в строке (до 20)"));
        apps.setFont(new Font(Font.MONOSPACED,Font.PLAIN,13)); controls.add(apps);
        var appList=new JScrollPane(apps); appList.setAlignmentX(LEFT_ALIGNMENT);
        applications.add(appList);
        var addApp=new JButton("Добавить приложение…"); addApp.setAlignmentX(LEFT_ALIGNMENT); controls.add(addApp); applications.add(addApp);
        addApp.addActionListener(event -> chooseApplication());
        tabs.addTab("Приложения",applications);

        JPanel projects=page("Создай сценарии в приложении «Команды» и укажи их точные названия.");
        project.setAlignmentX(LEFT_ALIGNMENT); projects.add(project); controls.add(project);
        field(projects,"Команда запуска","project.shortcut");
        field(projects,"Команда остановки (необязательно)","project.stop-shortcut");
        field(projects,"HTTP-адрес проверки состояния (необязательно)","project.health-url");
        projects.add(hint("Без команды остановки кнопки Stop/Restart недоступны. Без HTTP-адреса состояние не проверяется."));
        number(projects,"Таймаут одного действия, секунд","action.timeout-seconds",1,300);
        project.addActionListener(event -> updateProject());
        tabs.addTab("Проект",projects);

        JPanel files=page("Полученные файлы сохраняются в выбранную папку на этом Mac.");
        field(files,"Папка загрузок","upload.directory");
        var chooseFolder=new JButton("Выбрать папку…"); chooseFolder.setAlignmentX(LEFT_ALIGNMENT); controls.add(chooseFolder); files.add(chooseFolder);
        chooseFolder.addActionListener(event -> {
            var chooser=new JFileChooser(); chooser.setDialogTitle("Папка для файлов с iPhone");
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            if(chooser.showOpenDialog(this)==JFileChooser.APPROVE_OPTION)
                texts.get("upload.directory").setText(chooser.getSelectedFile().getAbsolutePath());
        });
        number(files,"Максимальный размер файла, МБ","upload.max-mb",1,100);
        files.add(hint("Можно указать ~ для домашней папки. Относительные пути считаются от каталога настроек."));
        tabs.addTab("Файлы",files);

        JPanel network=page("Для подключения iPhone выбери доступ в домашней сети.");
        host.setMaximumSize(new Dimension(Integer.MAX_VALUE,32)); host.setAlignmentX(LEFT_ALIGNMENT);
        network.add(new JLabel("Кому доступен пульт")); network.add(host); controls.add(host);
        number(network,"Порт сервера","server.port",1,65535);
        network.add(hint("После смены порта или доступа открой новый QR на Mac и переподключи iPhone. Пульт рассчитан на доверенную домашнюю сеть."));
        tabs.addTab("Сеть",network);

        JPanel alerts=page("Предупреждения отображаются в открытом пульте на телефоне.");
        number(alerts,"Предупреждать при заряде до, %","alerts.battery-percent",1,100);
        number(alerts,"Предупреждать при свободном месте меньше, ГБ","alerts.disk-free-gb",1,1000);
        tabs.addTab("Предупреждения",alerts);

        status.setEditable(false); status.setLineWrap(true); status.setWrapStyleWord(true);
        status.setOpaque(false); status.setBorder(BorderFactory.createEmptyBorder(8,4,4,4));
        var buttons=new JPanel(new FlowLayout(FlowLayout.RIGHT));
        var telegram = new JButton("Telegram…");
        telegram.addActionListener(event -> new TelegramDialog(this,app).setVisible(true));
        controls.add(telegram); buttons.add(telegram);
        buttons.add(reload); buttons.add(save); buttons.add(apply);
        var close=new JButton("Закрыть"); buttons.add(close); controls.add(close);
        close.addActionListener(event -> dispose()); reload.addActionListener(event -> load());
        save.addActionListener(event -> persist(false)); apply.addActionListener(event -> persist(true));
        JPanel bottom=new JPanel(new BorderLayout()); bottom.add(status,BorderLayout.CENTER); bottom.add(buttons,BorderLayout.SOUTH);
        var root=new JPanel(new BorderLayout(8,8)); root.setBorder(BorderFactory.createEmptyBorder(12,12,12,12));
        root.add(tabs,BorderLayout.CENTER); root.add(bottom,BorderLayout.SOUTH); setContentPane(root);
        load();
    }
    private static JPanel page(String description) {
        var panel=new JPanel(); panel.setLayout(new BoxLayout(panel,BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createEmptyBorder(16,16,16,16));
        panel.add(hint(description)); panel.add(Box.createVerticalStrut(12)); return panel;
    }
    private static JLabel hint(String text) {
        return new JLabel("<html><div style='width:490px'>"+text+"</div></html>");
    }
    private void field(JPanel page,String label,String key) {
        page.add(Box.createVerticalStrut(10)); page.add(new JLabel(label));
        var field=new JTextField(); field.setMaximumSize(new Dimension(Integer.MAX_VALUE,32));
        field.setAlignmentX(LEFT_ALIGNMENT);
        texts.put(key,field); controls.add(field); page.add(field);
    }
    private void number(JPanel page,String label,String key,int min,int max) {
        page.add(Box.createVerticalStrut(12)); page.add(new JLabel(label+" ("+min+"–"+max+")"));
        var field=new JTextField(8);
        field.setMaximumSize(new Dimension(150,32));
        field.setAlignmentX(LEFT_ALIGNMENT);
        numbers.put(key,field); controls.add(field); page.add(field);
    }
    private void load() {
        try {
            snapshot=store.read(); var values=snapshot.values();
            apps.setText(values.get("workspace.apps").replace(",","\n"));
            for(var entry:texts.entrySet()) entry.getValue().setText(values.get(entry.getKey()));
            for(var entry:numbers.entrySet()) entry.getValue().setText(values.get(entry.getKey()));
            project.setSelected(Boolean.parseBoolean(values.get("project.enabled").strip()));
            host.removeAllItems(); host.addItem(new HostChoice("0.0.0.0","Домашняя сеть — доступ с iPhone"));
            host.addItem(new HostChoice("127.0.0.1","Только этот Mac"));
            String savedHost=values.get("server.host");
            if(!savedHost.equals("0.0.0.0") && !savedHost.equals("127.0.0.1")) host.addItem(new HostChoice(savedHost,"Текущий адрес: "+savedHost));
            for(int i=0;i<host.getItemCount();i++) if(host.getItemAt(i).value().equals(savedHost)) host.setSelectedIndex(i);
            updateProject();
            tell("Настройки загружены. «Сохранить и применить» перезапустит работающий сервер; режим «Не засыпать» выключится.",false);
        } catch(Exception e) { tell("Не удалось прочитать настройки: "+e.getMessage(),true); }
    }
    private void updateProject() {
        for(String key:List.of("project.shortcut","project.stop-shortcut","project.health-url")) texts.get(key).setEnabled(project.isSelected());
    }
    private Map<String,String> values() {
        Map<String,String> values=new LinkedHashMap<>();
        values.put("workspace.apps",apps.getText().lines().map(String::strip).filter(s -> !s.isEmpty()).collect(java.util.stream.Collectors.joining(",")));
        for(var entry:texts.entrySet()) values.put(entry.getKey(),entry.getValue().getText().strip());
        for(var entry:numbers.entrySet()) {
            values.put(entry.getKey(),entry.getValue().getText().strip());
        }
        values.put("project.enabled",Boolean.toString(project.isSelected()));
        values.put("server.host",((HostChoice)host.getSelectedItem()).value());
        return values;
    }
    private void persist(boolean applyNow) {
        if(snapshot==null) { tell("Сначала перечитай настройки.",true); return; }
        Map<String,String> values;
        try { values=values(); }
        catch(Exception e) { tell("Проверь числовые поля: нужны целые числа в указанном диапазоне.",true); return; }
        busy(true); tell(applyNow ? "Сохраняем и применяем…" : "Сохраняем…",false);
        new SwingWorker<SettingsStore.Saved,Void>() {
            private SettingsStore.Saved saved;
            @Override protected SettingsStore.Saved doInBackground() throws Exception {
                saved=store.save(values,snapshot.revision());
                if(applyNow) app.applySettings();
                return saved;
            }
            @Override protected void done() {
                try {
                    var result=get(); snapshot=result.snapshot();
                    boolean active=result.config().equals(app.currentConfig());
                    tell(applyNow ? app.running() ? "Сохранено и применено. При смене сети или порта подключи iPhone через новый QR."
                            : "Сохранено. Сервер остановлен — запусти его через меню."
                            : active ? "Сохранено. Эти настройки уже используются."
                            : "Сохранено. Для применения перезапусти сервер через меню или нажми «Сохранить и применить».",false);
                } catch(InterruptedException e) { Thread.currentThread().interrupt(); tell("Сохранение прервано.",true);
                } catch(ExecutionException e) {
                    if(saved!=null) snapshot=saved.snapshot();
                    tell(e.getCause().getMessage(),true);
                } finally { busy(false); refreshed.run(); }
            }
        }.execute();
    }
    private void busy(boolean busy) {
        for(var control:controls) control.setEnabled(!busy);
        save.setEnabled(!busy); apply.setEnabled(!busy); reload.setEnabled(!busy);
        setDefaultCloseOperation(busy ? DO_NOTHING_ON_CLOSE : DISPOSE_ON_CLOSE);
        if(!busy) updateProject();
    }
    private void tell(String message,boolean error) {
        status.setForeground(error ? new Color(170,35,35) : UIManager.getColor("Label.foreground"));
        status.setText(message==null ? "Не удалось выполнить действие. Проверь журнал приложения." : message);
    }
    private void chooseApplication() {
        var chooser=new JFileChooser("/Applications"); chooser.setDialogTitle("Добавить приложение");
        chooser.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
        if(chooser.showOpenDialog(this)!=JFileChooser.APPROVE_OPTION) return;
        String name=chooser.getSelectedFile().getName();
        if(!name.endsWith(".app")) { tell("Выбери приложение с расширением .app.",true); return; }
        String appName=name.substring(0,name.length()-4);
        if(apps.getText().lines().map(String::strip).noneMatch(appName::equals))
            apps.append((apps.getText().isBlank() ? "" : "\n")+appName);
    }
}
