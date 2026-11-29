package ru.luxbridge;

import android.Manifest;
import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.net.ConnectivityManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final int SCAN = 15;
    private static final int CAMERA = 16;
    private TextView link, light, mode, pairingInfo;
    private EditText code;
    private Button scan, pair, connect, toggle;
    private Spinner themePicker;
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
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(getColor(R.color.surface));
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(22), dp(20), dp(22), dp(24));
        FrameLayout viewport = new FrameLayout(this);
        viewport.addView(page, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
        scroll.addView(viewport);
        if (Build.VERSION.SDK_INT >= 30) {
            scroll.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        setContentView(scroll);
        add(page, text("LuxBridge", 34, true, R.color.ink), 12);

        LinearLayout status = card();
        link = text("", 15, false, R.color.muted);
        light = text("", 30, true, R.color.ink);
        mode = text("", 15, true, R.color.ink);
        add(status, link, 0);
        add(status, light, 8);
        add(status, mode, 6);
        toggle = action("Включить автояркость", () -> service(LightService.TOGGLE));
        add(status, toggle, 12);
        connect = action("Подключиться", () -> {
            if ("Передача остановлена".equals(LightService.status().detail)) startTransmission(null);
            else stopService(new Intent(this, LightService.class));
        });
        add(status, connect, 6);
        LinearLayout columns = new LinearLayout(this);
        LinearLayout overview = new LinearLayout(this);
        overview.setOrientation(LinearLayout.VERTICAL);
        add(page, columns, 4);

        LinearLayout setup = card();
        add(setup, text("Сопряжение", 20, true, R.color.ink), 0);
        pairingInfo = text("Откройте LuxBridge на компьютере и покажите QR-код.", 14, false, R.color.muted);
        add(setup, pairingInfo, 8);
        scan = action("Сканировать QR-код", this::openScanner);
        add(setup, scan, 10);
        code = new EditText(this);
        code.setHint("Или вставьте код");
        code.setTextSize(15);
        code.setSingleLine(true);
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        add(setup, code, 6);
        pair = action("Подключить по коду", () -> pair(code.getText().toString().trim()));
        add(setup, pair, 6);
        if (state != null) code.setText(state.getString("code", ""));

        LinearLayout options = card();
        SensorManager hardware = getSystemService(SensorManager.class);
        Sensor sensor = hardware.getDefaultSensor(Sensor.TYPE_LIGHT, true);
        if (sensor == null) sensor = hardware.getDefaultSensor(Sensor.TYPE_LIGHT);
        if (sensor != null && !sensor.isWakeUpSensor()) {
            Switch keepCpu = new Switch(this);
            keepCpu.setText("Работа с погашенным экраном");
            keepCpu.setChecked(Connection.prefs(this).getBoolean("keep_cpu", false));
            keepCpu.setOnCheckedChangeListener((button, enabled) -> {
                Connection.prefs(this).edit().putBoolean("keep_cpu", enabled).apply();
                if (!"Передача остановлена".equals(LightService.status().detail)) service(null);
            });
            add(options, keepCpu, 0);
            add(options, text("При активной автояркости удерживает процессор телефона в рабочем состоянии.", 13,
                    false, R.color.muted), 8);
        } else {
            add(options, text(sensor == null ? "Системный датчик освещённости недоступен" : "Датчик поддерживает пробуждение",
                    14, false, R.color.muted), 0);
        }
        add(options, text("Тема", 15, true, R.color.ink), 14);
        themePicker = new Spinner(this, Spinner.MODE_DROPDOWN);
        String[] themes = {"system", "light", "dark"};
        ArrayAdapter<String> themeAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,
                new String[]{"Системная", "Светлая", "Тёмная"});
        themeAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        themePicker.setAdapter(themeAdapter);
        String selected = Connection.prefs(this).getString("theme", "system");
        themePicker.setSelection(java.util.Arrays.asList(themes).indexOf(selected));
        themePicker.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View selectedView, int index, long id) {
                if (themes[index].equals(Connection.prefs(MainActivity.this).getString("theme", "system"))) return;
                Connection.prefs(MainActivity.this).edit().putString("theme", themes[index]).apply();
                recreate();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        add(options, themePicker, 4);
        add(options, action("Добавить виджет", this::pinWidget), 10);
        arrange(columns, overview, status, setup, options, false);
        viewport.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int width = right - left;
            if (width <= 0 || (width == oldRight - oldLeft && page.getLayoutParams().width > 0)) return;
            int contentWidth = Math.min(width, dp(1050));
            if (page.getLayoutParams().width != contentWidth) {
                page.setLayoutParams(new FrameLayout.LayoutParams(contentWidth, -2, Gravity.CENTER_HORIZONTAL));
            }
            boolean expanded = contentWidth >= dp(660);
            if (expanded != (columns.getOrientation() == LinearLayout.HORIZONTAL)) {
                arrange(columns, overview, status, setup, options, expanded);
            }
        });
        render();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("code", code.getText().toString());
        super.onSaveInstanceState(state);
    }

    private void arrange(LinearLayout columns, LinearLayout overview, LinearLayout status,
                         LinearLayout setup, LinearLayout options, boolean expanded) {
        overview.removeAllViews();
        columns.removeAllViews();
        columns.setOrientation(expanded ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (expanded) {
            add(overview, status, 0);
            add(overview, options, 14);
            columns.addView(overview, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, -2, 1);
            right.setMarginStart(dp(32));
            columns.addView(setup, right);
        } else {
            add(columns, status, 0);
            add(columns, setup, 14);
            add(columns, options, 14);
        }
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
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable background = new GradientDrawable();
        background.setColor(getColor(R.color.card));
        background.setCornerRadius(dp(22));
        card.setBackground(background);
        return card;
    }

    private Button action(String title, Runnable pressed) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setBackgroundTintList(ColorStateList.valueOf(getColor(R.color.accent)));
        button.setTextColor(getColor(R.color.onAccent));
        button.setOnClickListener(view -> pressed.run());
        return button;
    }

    private void render() {
        LightService.Status status = LightService.status();
        boolean paired = Connection.prefs(this).contains("key");
        link.setText(status.detail);
        light.setText(status.lux == null ? "— лк" : status.lux + " лк");
        mode.setText(status.auto == null ? "Автояркость · —" :
                status.auto ? status.active ? "Автояркость включена" : "Автояркость на паузе" : "Автояркость выключена");
        toggle.setEnabled(status.connected);
        toggle.setText(Boolean.TRUE.equals(status.auto) ? "Выключить автояркость" : "Включить автояркость");
        connect.setVisibility(paired ? View.VISIBLE : View.GONE);
        connect.setText("Передача остановлена".equals(status.detail) ? "Подключиться" : "Остановить передачу");
        if (!pairing) {
            pairingInfo.setText(paired ? "Компьютер сохранён. Новый код заменит сопряжение."
                    : "Откройте LuxBridge на компьютере и покажите QR-код.");
        }
        themePicker.setEnabled(!pairing);
        scan.setEnabled(!pairing);
        pair.setEnabled(!pairing);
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
        pairingInfo.setText("Проверяем компьютер…");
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
                    startTransmission(LightService.REFRESH);
                    render();
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    pairing = false;
                    if (isDestroyed()) return;
                    render();
                    pairingInfo.setText(Connection.pairingError(error, endpoint));
                });
            }
        }, "LuxBridge-Pair").start();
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
