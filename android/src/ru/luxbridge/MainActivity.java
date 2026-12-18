package ru.luxbridge;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.function.Consumer;

public final class MainActivity extends Activity {
    private static final int SCAN = 15;
    private static final int CAMERA = 16;
    private static final int SAVE_BACKUP = 21;
    private static final int OPEN_BACKUP = 22;
    private static final int OVERVIEW = 0;
    private static final int CONNECTION = 1;
    private static final int SETTINGS = 2;
    private ScrollView scroll;
    private LinearLayout page, pairingForm;
    private LinearLayout[] screens;
    private Button[] navigation;
    private int screen = OVERVIEW;
    private boolean replacing, enteringCode;
    private String pairingError;
    private TextView link, light, mode, pairingInfo, pairedInfo;
    private EditText code;
    private Button scan, pair, connect, toggle, replace, codeOption;
    private Spinner themePicker, accentPicker;
    private AccentPalette accent;
    private boolean night;
    private Button exportBackup, importBackup;
    private byte[] backupToSave;
    private boolean backupBusy;
    private boolean pairing;
    private final BroadcastReceiver changed = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { render(); }
    };

    @Override protected void attachBaseContext(Context base) {
        String theme = Connection.prefs(base).getString("theme", "system");
        if (!"system".equals(theme)) {
            Configuration config = new Configuration();
            config.uiMode = (base.getResources().getConfiguration().uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                    | ("dark".equals(theme) ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
            base = base.createConfigurationContext(config);
        }
        super.attachBaseContext(base);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) backupToSave = state.getByteArray("encrypted_backup");
        accent = AccentPalette.fromKey(Connection.prefs(this).getString("accent", "blue"));
        night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        LinearLayout shell = column();
        shell.setBackgroundColor(getColor(R.color.surface));
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), dp(12), dp(20), dp(12));
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.ic_lux);
        header.addView(mark, new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView name = text("LuxBridge", 23, true, R.color.ink);
        LinearLayout.LayoutParams nameLayout = new LinearLayout.LayoutParams(-2, -2);
        nameLayout.setMarginStart(dp(10));
        header.addView(name, nameLayout);
        shell.addView(header, new LinearLayout.LayoutParams(-1, -2));

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        page = column();
        page.setPadding(dp(20), dp(6), dp(20), dp(24));
        FrameLayout viewport = new FrameLayout(this);
        viewport.addView(page, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
        scroll.addView(viewport);
        shell.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        screens = new LinearLayout[]{overview(), connection(state), preferences()};
        navigation = new Button[screens.length];
        LinearLayout nav = new LinearLayout(this);
        nav.setGravity(Gravity.CENTER);
        nav.setPadding(dp(10), dp(7), dp(10), dp(8));
        nav.setBackgroundColor(getColor(R.color.card));
        String[] labels = {"Обзор", "Связь", "Настройки"};
        for (int i = 0; i < labels.length; i++) {
            int destination = i;
            navigation[i] = action(labels[i], () -> showScreen(destination), false);
            LinearLayout.LayoutParams tab = new LinearLayout.LayoutParams(0, -2, 1);
            tab.setMargins(dp(2), 0, dp(2), 0);
            nav.addView(navigation[i], tab);
        }
        shell.addView(nav, new LinearLayout.LayoutParams(-1, -2));

        if (Build.VERSION.SDK_INT >= 30) {
            shell.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        setContentView(shell);
        viewport.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int width = right - left;
            if (width <= 0 || (width == oldRight - oldLeft && page.getLayoutParams().width > 0)) return;
            int contentWidth = Math.min(width, dp(880));
            if (page.getLayoutParams().width != contentWidth) {
                page.setLayoutParams(new FrameLayout.LayoutParams(contentWidth, -2, Gravity.CENTER_HORIZONTAL));
            }
            arrangeOverview(contentWidth >= dp(620));
        });
        if (state != null) {
            replacing = state.getBoolean("replacing");
            enteringCode = state.getBoolean("entering_code");
        }
        showScreen(state == null ? OVERVIEW : state.getInt("screen", OVERVIEW));
        render();
    }

    private LinearLayout overview() {
        LinearLayout view = column();
        LinearLayout readings = card(accent.tint(getColor(R.color.surface), night, 0.18f));
        add(readings, text("Освещённость", 16, true, R.color.ink), 0);
        light = text("— лк", 48, true, R.color.ink);
        add(readings, light, 12);
        link = text("", 14, false, R.color.muted);
        add(readings, link, 6);
        LinearLayout controls = card();
        add(controls, text("Автояркость компьютера", 19, true, R.color.ink), 0);
        mode = text("", 14, false, R.color.muted);
        add(controls, mode, 6);
        toggle = action("Включить автояркость", () -> service(LightService.TOGGLE), true);
        add(controls, toggle, 16);
        connect = action("Подключиться", () -> {
            if (!Connection.prefs(this).contains("key")) {
                showScreen(CONNECTION);
            } else if ("Передача остановлена".equals(LightService.status().detail)) {
                startTransmission(null);
            } else {
                stopService(new Intent(this, LightService.class));
            }
        }, false);
        add(controls, connect, 8);
        add(view, readings, 0);
        add(view, controls, 12);
        return view;
    }

    private LinearLayout connection(Bundle state) {
        LinearLayout view = column();
        LinearLayout setup = card();
        add(setup, text("Подключение компьютера", 21, true, R.color.ink), 0);
        pairedInfo = text("Компьютер сохранён", 15, false, R.color.muted);
        add(setup, pairedInfo, 6);
        replace = action("Заменить компьютер", () -> {
            replacing = !replacing;
            pairingError = null;
            render();
        }, false);
        add(setup, replace, 10);

        pairingForm = column();
        pairingInfo = text("", 15, false, R.color.muted);
        add(pairingForm, pairingInfo, 0);
        scan = action("Сканировать QR-код", this::openScanner, true);
        add(pairingForm, scan, 14);
        codeOption = action("Ввести код вручную", () -> {
            enteringCode = !enteringCode;
            render();
        }, false);
        add(pairingForm, codeOption, 6);
        code = new EditText(this);
        code.setHint("Код с компьютера");
        code.setTextSize(15);
        code.setSingleLine(true);
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        if (state != null) code.setText(state.getString("code", ""));
        add(pairingForm, code, 10);
        pair = action("Подключить по коду", () -> pair(code.getText().toString().trim()), true);
        add(pairingForm, pair, 4);
        add(setup, pairingForm, 8);
        add(view, setup, 0);
        return view;
    }

    private LinearLayout preferences() {
        LinearLayout view = column();
        LinearLayout options = card();
        add(options, text("Оформление", 19, true, R.color.ink), 0);
        themePicker = appearancePicker("Тема приложения", "theme", "system",
                new String[]{"system", "light", "dark"}, new String[]{"Системная тема", "Светлая тема", "Тёмная тема"});
        add(options, themePicker, 4);
        add(options, text("Акцентный цвет", 15, true, R.color.ink), 10);
        AccentPalette[] palettes = AccentPalette.values();
        String[] keys = new String[palettes.length];
        String[] labels = new String[palettes.length];
        for (int i = 0; i < palettes.length; i++) {
            keys[i] = palettes[i].key;
            labels[i] = palettes[i].label;
        }
        accentPicker = appearancePicker("Акцентный цвет", "accent", "blue", keys, labels);
        add(options, accentPicker, 4);
        add(view, options, 0);

        LinearLayout background = card();
        add(background, text("Датчик и виджет", 19, true, R.color.ink), 0);
        SensorManager hardware = getSystemService(SensorManager.class);
        Sensor sensor = hardware.getDefaultSensor(Sensor.TYPE_LIGHT, true);
        if (sensor == null) sensor = hardware.getDefaultSensor(Sensor.TYPE_LIGHT);
        if (sensor != null && !sensor.isWakeUpSensor()) {
            Switch keepCpu = new Switch(this);
            keepCpu.setText("Работа с погашенным экраном");
            keepCpu.setTextColor(getColor(R.color.ink));
            int[][] checked = {{android.R.attr.state_checked}, {}};
            int selectedColor = accent.color(night);
            keepCpu.setThumbTintList(new ColorStateList(checked, new int[]{selectedColor, getColor(R.color.muted)}));
            keepCpu.setTrackTintList(new ColorStateList(checked, new int[]{
                    accent.tint(getColor(R.color.surface), night, 0.42f), getColor(R.color.outline)}));
            keepCpu.setMinHeight(dp(48));
            keepCpu.setChecked(Connection.prefs(this).getBoolean("keep_cpu", false));
            keepCpu.setOnCheckedChangeListener((button, enabled) -> {
                Connection.prefs(this).edit().putBoolean("keep_cpu", enabled).apply();
                if (!"Передача остановлена".equals(LightService.status().detail)) service(null);
            });
            add(background, keepCpu, 6);
            add(background, text("Может увеличить расход батареи.", 13, false, R.color.muted), 0);
        } else if (sensor == null) {
            add(background, text("Датчик освещённости недоступен", 14, false, R.color.muted), 6);
        }
        add(background, action("Добавить виджет", this::pinWidget, false), 12);
        add(view, background, 12);

        LinearLayout recovery = card();
        add(recovery, text("Резервная копия", 19, true, R.color.ink), 0);
        add(recovery, text("Сохраните подключение для восстановления после переустановки.", 14, false, R.color.muted), 6);
        exportBackup = action("Сохранить копию", this::exportBackup, false);
        importBackup = action("Восстановить из файла", this::pickBackup, false);
        add(recovery, exportBackup, 12);
        add(recovery, importBackup, 6);
        add(view, recovery, 12);
        return view;
    }

    private Spinner appearancePicker(String name, String key, String fallback, String[] choices, String[] labels) {
        Spinner picker = new Spinner(this, Spinner.MODE_DROPDOWN);
        picker.setMinimumHeight(dp(48));
        picker.setContentDescription(name);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        picker.setAdapter(adapter);
        String current = Connection.prefs(this).getString(key, fallback);
        picker.setSelection(Math.max(0, Arrays.asList(choices).indexOf(current)));
        picker.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View selected, int index, long id) {
                if (choices[index].equals(Connection.prefs(MainActivity.this).getString(key, fallback))) return;
                Connection.prefs(MainActivity.this).edit().putString(key, choices[index]).apply();
                recreate();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        return picker;
    }

    private void showScreen(int destination) {
        if (screen == destination && page.getChildCount() != 0) return;
        if (code.hasFocus()) {
            getSystemService(android.view.inputmethod.InputMethodManager.class)
                    .hideSoftInputFromWindow(code.getWindowToken(), 0);
            code.clearFocus();
        }
        screen = destination;
        page.removeAllViews();
        add(page, screens[destination], 0);
        scroll.scrollTo(0, 0);
        for (int i = 0; i < navigation.length; i++) {
            boolean current = i == destination;
            navigation[i].setSelected(current);
            styleAction(navigation[i], current);
        }
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (screen != OVERVIEW) showScreen(OVERVIEW);
        else super.onBackPressed();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("screen", screen);
        state.putBoolean("replacing", replacing);
        state.putBoolean("entering_code", enteringCode);
        state.putString("code", code.getText().toString());
        if (backupToSave != null) state.putByteArray("encrypted_backup", backupToSave);
        super.onSaveInstanceState(state);
    }

    private void arrangeOverview(boolean expanded) {
        LinearLayout overview = screens[OVERVIEW];
        int orientation = expanded ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL;
        if (overview.getOrientation() == orientation) return;
        View readings = overview.getChildAt(0);
        View controls = overview.getChildAt(1);
        overview.removeAllViews();
        overview.setOrientation(orientation);
        if (expanded) {
            overview.addView(readings, new LinearLayout.LayoutParams(0, -1, 1));
            LinearLayout.LayoutParams side = new LinearLayout.LayoutParams(0, -2, 1);
            side.setMarginStart(dp(14));
            overview.addView(controls, side);
        } else {
            add(overview, readings, 0);
            add(overview, controls, 12);
        }
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private TextView text(String label, int size, boolean bold, int color) {
        TextView text = new TextView(this);
        text.setText(label);
        text.setTextSize(size);
        text.setTextColor(getColor(color));
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    private void add(LinearLayout parent, View child, int margin) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(margin);
        parent.addView(child, layout);
    }

    private LinearLayout card() {
        return card(getColor(R.color.card));
    }

    private LinearLayout card(int color) {
        LinearLayout card = column();
        card.setPadding(dp(18), dp(18), dp(18), dp(18));
        card.setBackground(rounded(color, 22));
        return card;
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        return background;
    }

    private Button action(String title, Runnable pressed, boolean primary) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setPadding(dp(10), dp(8), dp(10), dp(8));
        button.setOnClickListener(view -> pressed.run());
        styleAction(button, primary);
        return button;
    }

    private void styleAction(Button button, boolean primary) {
        int[][] states = {{-android.R.attr.state_enabled}, {}};
        int accentColor = accent.color(night);
        int secondary = accent.tint(getColor(R.color.card), night, 0.09f);
        int base = primary ? accentColor : secondary;
        int ink = primary ? (night ? 0xff151923 : Color.WHITE) : getColor(R.color.ink);
        GradientDrawable background = rounded(base, 14);
        background.setColor(new ColorStateList(states, new int[]{secondary, base}));
        int ripple = (primary ? ink : accentColor) & 0x00ffffff | 0x33000000;
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), background, null));
        button.setTextColor(new ColorStateList(states, new int[]{getColor(R.color.muted), ink}));
    }

    private void render() {
        LightService.Status status = LightService.status();
        boolean paired = Connection.prefs(this).contains("key");
        link.setText(status.connected ? "Телефон подключён к компьютеру"
                : paired ? status.detail : "Компьютер ещё не подключён");
        light.setText(status.lux == null ? "— лк" : status.lux + " лк");
        mode.setText(status.auto == null ? "Доступно после подключения"
                : status.auto ? status.active ? "Включена" : "На паузе · ждём показаний"
                : "Выключена");
        toggle.setVisibility(paired ? View.VISIBLE : View.GONE);
        toggle.setEnabled(status.connected);
        toggle.setText(Boolean.TRUE.equals(status.auto) ? "Выключить" : "Включить");
        boolean stopped = "Передача остановлена".equals(status.detail);
        connect.setText(!paired ? "Подключить компьютер" : stopped ? "Подключиться" : "Остановить передачу");
        boolean connectionActionIsPrimary = !paired || stopped;
        if (connect.isSelected() != connectionActionIsPrimary) {
            connect.setSelected(connectionActionIsPrimary);
            styleAction(connect, connectionActionIsPrimary);
        }

        boolean ready = !pairing && !backupBusy;
        pairedInfo.setVisibility(paired ? View.VISIBLE : View.GONE);
        pairedInfo.setText(status.connected ? "Компьютер сохранён и подключён" : "Компьютер сохранён");
        replace.setVisibility(paired ? View.VISIBLE : View.GONE);
        replace.setText(replacing ? "Отмена" : "Заменить компьютер");
        replace.setEnabled(ready);
        pairingForm.setVisibility(!paired || replacing ? View.VISIBLE : View.GONE);
        pairingInfo.setText(pairing ? "Проверяем компьютер…"
                : pairingError != null ? pairingError : "Откройте LuxBridge на компьютере и отсканируйте его QR-код.");
        codeOption.setText(enteringCode ? "Скрыть поле кода" : "Ввести код вручную");
        codeOption.setEnabled(ready);
        code.setVisibility(enteringCode ? View.VISIBLE : View.GONE);
        pair.setVisibility(enteringCode ? View.VISIBLE : View.GONE);
        themePicker.setEnabled(ready);
        accentPicker.setEnabled(ready);
        scan.setEnabled(ready);
        pair.setEnabled(ready);
        exportBackup.setEnabled(ready && paired);
        importBackup.setEnabled(ready);
    }

    @Override public void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(LightService.CHANGED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(changed, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(changed, filter);
        render();
    }

    @Override public void onStop() {
        unregisterReceiver(changed);
        super.onStop();
    }

    private void openScanner() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA);
        } else {
            startActivityForResult(new Intent(this, ScanActivity.class), SCAN);
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == CAMERA && grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) openScanner();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == SCAN && result == RESULT_OK && data != null) pair(data.getStringExtra("code"));
        if (request == SAVE_BACKUP) {
            byte[] file = backupToSave;
            backupToSave = null;
            if (result == RESULT_OK && data != null && data.getData() != null && file != null) {
                Uri uri = data.getData();
                backupWork(() -> {
                    try (OutputStream stream = getContentResolver().openOutputStream(uri, "wt")) {
                        if (stream == null) throw new java.io.IOException();
                        stream.write(file);
                    }
                }, () -> toast("Резервная копия сохранена"), "Не удалось записать файл");
            }
        }
        if (request == OPEN_BACKUP && result == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            askBackupPassword(false, password -> backupWork(() -> {
                try (InputStream stream = getContentResolver().openInputStream(uri)) {
                    PairingBackup.importInto(Connection.prefs(this), stream, password);
                } finally {
                    Arrays.fill(password, (char) 0);
                }
            }, () -> {
                startTransmission(LightService.REFRESH);
                LuxWidget.refresh(this);
                code.setText("");
                replacing = false;
                enteringCode = false;
                showScreen(OVERVIEW);
                recreate();
                toast("Сопряжение восстановлено");
            }, "Не удалось открыть копию. Проверьте пароль и файл."));
        }
    }

    private void pair(String value) {
        if (value == null || pairing) return;
        final Connection.Endpoint endpoint;
        final String ticket;
        try {
            String[] parts = value.trim().split("\\|", -1);
            if (parts.length != 6 || !"LB1".equals(parts[0]) || !parts[4].matches("[a-zA-Z0-9_-]{24}")) {
                throw new IllegalArgumentException();
            }
            endpoint = new Connection.Endpoint(parts[1], Integer.parseInt(parts[2]), parts[3], parts[5]);
            ticket = parts[4];
        } catch (IllegalArgumentException error) {
            toast("Проверьте код сопряжения");
            return;
        }
        pairing = true;
        pairingError = null;
        render();
        Context context = getApplicationContext();
        new Thread(() -> {
            try (Connection connection = Connection.open(context,
                    Connection.wifi(getSystemService(ConnectivityManager.class)), endpoint)) {
                String key = connection.exchange(new JSONObject().put("op", "pair").put("code", ticket)).getString("key");
                endpoint.save(Connection.prefs(context), key);
                runOnUiThread(() -> {
                    pairing = false;
                    if (isDestroyed()) return;
                    code.setText("");
                    replacing = false;
                    enteringCode = false;
                    showScreen(OVERVIEW);
                    startTransmission(LightService.REFRESH);
                    render();
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    pairing = false;
                    if (isDestroyed()) return;
                    pairingError = Connection.pairingError(error, endpoint);
                    render();
                });
            }
        }, "LuxBridge-Pair").start();
    }

    private void pickBackup() {
        openDocument(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                OPEN_BACKUP);
    }

    private void exportBackup() {
        askBackupPassword(true, password -> backupWork(() -> {
            try {
                backupToSave = PairingBackup.exportFrom(Connection.prefs(this), password);
            } finally {
                Arrays.fill(password, (char) 0);
            }
        }, () -> openDocument(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "LuxBridge.lbx"), SAVE_BACKUP),
                "Не удалось создать резервную копию"));
    }

    private void openDocument(Intent intent, int request) {
        try {
            startActivityForResult(intent, request);
        } catch (android.content.ActivityNotFoundException error) {
            toast("Системный выбор файлов недоступен");
        }
    }

    private EditText passwordField(String hint) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(256)});
        field.setHint(hint);
        field.setSaveEnabled(false);
        return field;
    }

    private void askBackupPassword(boolean export, Consumer<char[]> proceed) {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(24), 0, dp(24), 0);
        EditText password = passwordField(export ? "Пароль, от 12 символов" : "Пароль резервной копии");
        EditText repeat = passwordField("Повторите пароль");
        add(fields, password, 0);
        if (export) add(fields, repeat, 4);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(export ? "Защитить резервную копию" : "Восстановить сопряжение")
                .setMessage(export ? "Запомните пароль и сохраните файл в папку «Загрузки»."
                        : "Сопряжение и настройки будут заменены данными из файла.")
                .setView(fields)
                .setNegativeButton("Отмена", null).setPositiveButton("Продолжить", null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (password.length() < 12) {
                password.setError("Введите не менее 12 символов");
                return;
            }
            if (export && !TextUtils.equals(password.getText(), repeat.getText())) {
                repeat.setError("Пароли не совпадают");
                return;
            }
            char[] secret = new char[password.length()];
            TextUtils.getChars(password.getText(), 0, password.length(), secret, 0);
            dialog.dismiss();
            proceed.accept(secret);
        }));
        dialog.setOnDismissListener(ignored -> {
            password.getText().clear();
            repeat.getText().clear();
        });
        dialog.show();
    }

    private interface BackupWork { void run() throws Exception; }

    private void backupWork(BackupWork work, Runnable complete, String errorMessage) {
        backupBusy = true;
        render();
        new Thread(() -> {
            boolean succeeded;
            try {
                work.run();
                succeeded = true;
            } catch (Exception error) {
                succeeded = false;
            }
            boolean result = succeeded;
            runOnUiThread(() -> {
                backupBusy = false;
                if (isDestroyed()) return;
                render();
                if (result) complete.run();
                else toast(errorMessage);
            });
        }, "LuxBridge-backup").start();
    }

    private void pinWidget() {
        AppWidgetManager manager = AppWidgetManager.getInstance(this);
        if (manager.isRequestPinAppWidgetSupported()) {
            manager.requestPinAppWidget(new ComponentName(this, LuxWidget.class), null, null);
        } else toast("Добавьте LuxBridge через меню виджетов домашнего экрана");
    }

    private void startTransmission(String action) {
        service(action);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED && !Connection.prefs(this).getBoolean("asked_notifications", false)) {
            Connection.prefs(this).edit().putBoolean("asked_notifications", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 17);
        }
    }

    private void service(String action) {
        try {
            startForegroundService(new Intent(this, LightService.class).setAction(action));
        } catch (IllegalStateException error) {
            toast("Откройте приложение и повторите подключение");
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }
}
