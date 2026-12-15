package dev.h1llop.macremote;

import java.awt.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ExecutionException;
import javax.swing.*;
import javax.swing.event.*;

final class TelegramDialog extends JDialog {
    private final AppRuntime app;
    private final JPasswordField token = new JPasswordField(30);
    private final JCheckBox enabled = new JCheckBox("Отправлять приглашения при запуске Mac Remote");
    private final JComboBox<String> address = new JComboBox<>();
    private final JPanel people = new JPanel();
    private final Map<Long,String> names = new TreeMap<>();
    private final Map<Long,JCheckBox> checks = new TreeMap<>();
    private final JButton find = new JButton("Найти пользователей");
    private final JButton save = new JButton("Сохранить");
    private final JButton send = new JButton("Сохранить и отправить");
    private final JLabel status = new JLabel();
    private final javax.swing.Timer monitor;
    private boolean searching;

    TelegramDialog(JFrame owner, AppRuntime app) {
        super(owner,"Mac Remote — Telegram",true);
        this.app = app;
        monitor = new javax.swing.Timer(500, event -> showDelivery());
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        var settings = app.telegram();
        var root = new JPanel(new BorderLayout(8,10));
        root.setBorder(BorderFactory.createEmptyBorder(16,18,14,18));
        var top = new JPanel(new GridLayout(0,1,0,3));
        top.add(enabled);
        enabled.setSelected(settings.enabled());
        top.add(new JLabel("1. Создай отдельного бота у @BotFather и вставь токен ниже."));
        token.setText(settings.token());
        token.getAccessibleContext().setAccessibleName("Токен Telegram-бота");
        top.add(token);
        top.add(new JLabel("2. Попроси каждого получателя отправить боту /start в личном чате."));
        var lookup = new JPanel(new BorderLayout(12,0));
        lookup.add(find,BorderLayout.WEST);
        lookup.add(new JLabel("Сверь имя и числовой ID перед выбором."));
        top.add(lookup);
        top.add(new JLabel("3. Отметь получателей. Ссылка даёт полный доступ к пульту на время сеанса."));
        root.add(top,BorderLayout.NORTH);
        people.setLayout(new BoxLayout(people,BoxLayout.Y_AXIS));
        root.add(new JScrollPane(people),BorderLayout.CENTER);
        var bottom = new JPanel(new GridLayout(0,1,0,3));
        var row = new JPanel(new BorderLayout(10,0));
        row.add(new JLabel("Адрес домашней сети"),BorderLayout.WEST);
        row.add(address);
        address.addItem("Автоматически");
        var options = new LinkedHashSet<>(app.addresses());
        if (!settings.address().isEmpty()) options.add(settings.address());
        options.forEach(address::addItem);
        if (!settings.address().isEmpty()) address.setSelectedItem(settings.address());
        bottom.add(row);
        bottom.add(new JLabel("Ссылка одноразовая, на 10 минут. Снятие отметки и сохранение закроют сеанс."));
        bottom.add(status);
        var actions = new JPanel(new FlowLayout(FlowLayout.RIGHT,6,0));
        var close = new JButton("Закрыть");
        actions.add(save); actions.add(send); actions.add(close); bottom.add(actions);
        root.add(bottom,BorderLayout.SOUTH);
        setContentPane(root);
        setSize(670,570); setMinimumSize(new Dimension(640,520)); setLocationRelativeTo(owner);
        restore();
        showDelivery();
        token.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { restore(); }
            public void removeUpdate(DocumentEvent e) { restore(); }
            public void changedUpdate(DocumentEvent e) { restore(); }
        });
        close.addActionListener(event -> dispose());
        find.addActionListener(event -> discover());
        enabled.addActionListener(event -> updateButtons());
        save.addActionListener(event -> persist(false));
        send.addActionListener(event -> persist(true));
    }

    private String secret() { return new String(token.getPassword()).strip(); }

    private void restore() {
        monitor.stop();
        names.clear();
        var settings = app.telegram();
        if (secret().equals(settings.token())) names.putAll(settings.recipients());
        render(Set.copyOf(names.keySet()));
        status.setText("Нажми «Найти пользователей» после /start.");
    }

    private Set<Long> selected() {
        Set<Long> result = new HashSet<>();
        checks.forEach((id,box) -> { if (box.isSelected()) result.add(id); });
        return result;
    }

    private void render(Set<Long> selected) {
        checks.clear();
        people.removeAll();
        if (names.isEmpty()) people.add(new JLabel("Нет выбранных пользователей."));
        names.forEach((id,name) -> {
            var box = new JCheckBox(id+"   "+name,selected.contains(id));
            checks.put(id,box);
            box.addActionListener(event -> updateButtons());
            people.add(box);
        });
        people.revalidate(); people.repaint();
        updateButtons();
    }

    private void updateButtons() {
        find.setEnabled(!searching && !secret().isEmpty());
        token.setEnabled(!searching);
        save.setEnabled(!searching);
        send.setEnabled(!searching && !monitor.isRunning() && enabled.isSelected()
                && !selected().isEmpty() && app.running());
    }

    private void discover() {
        monitor.stop();
        String key = secret();
        searching = true; updateButtons();
        status.setText("Получаем личные чаты из Telegram…");
        new SwingWorker<Map<Long,String>,Void>() {
            protected Map<Long,String> doInBackground() throws Exception {
                return new TelegramBot().discover(key);
            }
            protected void done() {
                if (!isDisplayable()) return;
                searching = false;
                try {
                    var found = get();
                    names.putAll(found);
                    render(selected());
                    status.setText(found.isEmpty() ? "Нет свежих /start. Отправь /start боту и повтори поиск."
                            : "Найдено чатов — " + found.size() + ". Выбери получателей и сохрани.");
                } catch (ExecutionException ex) {
                    var cause = ex.getCause();
                    status.setText(cause instanceof IOException || cause instanceof IllegalArgumentException
                            ? cause.getMessage() : "Не удалось получить список.");
                } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                updateButtons();
            }
        }.execute();
    }

    private void persist(boolean deliver) {
        monitor.stop();
        var chosen = new TreeMap<>(names);
        chosen.keySet().retainAll(selected());
        try {
            boolean removingLast = chosen.isEmpty() && !app.telegram().recipients().isEmpty();
            var next = new TelegramSettings(enabled.isSelected() && !removingLast, secret(), chosen,
                    address.getSelectedIndex()==0 ? "" : (String) address.getSelectedItem());
            app.saveTelegram(next);
            enabled.setSelected(next.enabled());
            if (deliver) {
                app.notifyTelegram();
                showDelivery();
            } else status.setText("Сохранено. " + (next.enabled() ? "Приглашения придут при запуске." : "Доступ через Telegram выключен."));
        } catch (IllegalArgumentException ex) { status.setText(ex.getMessage()); }
        catch (IOException ex) { status.setText("Не удалось сохранить настройки Telegram."); }
        updateButtons();
    }

    private void showDelivery() {
        if (app.sendingTelegram()) monitor.start();
        else monitor.stop();
        status.setText(app.telegramStatus());
        updateButtons();
    }
    @Override public void dispose() { monitor.stop(); super.dispose(); }
}
