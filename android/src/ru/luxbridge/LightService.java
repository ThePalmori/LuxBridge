package ru.luxbridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.util.Objects;

public final class LightService extends Service implements SensorEventListener {
    static final String TOGGLE = "ru.luxbridge.TOGGLE";
    static final String STOP = "ru.luxbridge.STOP";
    static final String REFRESH = "ru.luxbridge.REFRESH";
    static final String CHANGED = "ru.luxbridge.CHANGED";
    private static final String CHANNEL = "connection";
    private static final long HEARTBEAT = 4000;
    private final Handler main = new Handler(android.os.Looper.getMainLooper());
    private HandlerThread thread;
    private Handler worker;
    private ConnectivityManager manager;
    private SensorManager sensors;
    private Sensor sensor;
    private boolean sensorRunning, started;
    private volatile boolean stopped;
    private PowerManager.WakeLock awake;
    private Network network;
    private Connection connection;
    private String key;
    private volatile Float lux;
    private long delay = 2000;
    private final Runnable update = this::tick;
    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network changed) {
            worker.post(() -> {
                if (connection == null) schedule(0);
            });
        }
        @Override public void onLost(Network lost) {
            worker.post(() -> {
                if (lost.equals(network)) {
                    close();
                    publish(false, false, null, "Wi-Fi отключён", null, 0);
                }
                schedule(0);
            });
        }
    };

    static final class Status {
        final boolean connected, active;
        final Boolean auto;
        final Integer lux;
        final String detail;
        final long revision, stamp;

        Status(boolean connected, boolean active, Boolean auto, Integer lux, String detail, long revision) {
            this.connected = connected;
            this.active = active;
            this.auto = auto;
            this.lux = lux;
            this.detail = detail;
            this.revision = revision;
            stamp = SystemClock.elapsedRealtime();
        }

        boolean sameScreen(Status other) {
            return connected == other.connected && active == other.active && Objects.equals(auto, other.auto)
                    && Objects.equals(lux, other.lux) && detail.equals(other.detail);
        }

        boolean recent() {
            return connected && SystemClock.elapsedRealtime() - stamp < 26000;
        }
    }

    private static volatile Status status = new Status(false, false, null, null, "Передача остановлена", 0);

    static Status status() {
        Status value = status;
        if (value.connected && !value.recent()) {
            return new Status(false, false, value.auto, null, "Ожидание связи", value.revision);
        }
        return value;
    }

    @Override public void onCreate() {
        super.onCreate();
        manager = getSystemService(ConnectivityManager.class);
        sensors = getSystemService(SensorManager.class);
        Sensor wake = sensors.getDefaultSensor(Sensor.TYPE_LIGHT, true);
        sensor = wake != null ? wake : sensors.getDefaultSensor(Sensor.TYPE_LIGHT);
        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LuxBridge:Light");
        awake.setReferenceCounted(false);
        thread = new HandlerThread("LuxBridge-WiFi");
        thread.start();
        worker = new Handler(thread.getLooper());
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Передача освещённости", NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (STOP.equals(action) || !Connection.prefs(this).contains("key")) {
            stopSelf();
            return START_NOT_STICKY;
        }
        Status pressed = status();
        if (!started) {
            startForeground(1, notification("Подключение к компьютеру"));
            started = true;
            manager.registerNetworkCallback(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), callback);
        }
        worker.post(() -> {
            if (TOGGLE.equals(action) && pressed.recent() && pressed.auto != null && connection != null) {
                toggle(pressed);
            }
            if (REFRESH.equals(action)) close();
            schedule(0);
        });
        return START_STICKY;
    }

    private void toggle(Status pressed) {
        try {
            updateStatus(connection.exchange(new JSONObject().put("op", "mode").put("auto", !pressed.auto)
                    .put("revision", pressed.revision)));
        } catch (Exception error) {
            close();
            publish(false, false, null, "Связь прервалась", null, 0);
        }
    }

    private void schedule(long millis) {
        worker.removeCallbacks(update);
        if (!stopped) worker.postDelayed(update, millis);
    }

    private void tick() {
        if (stopped) return;
        Network selected = Connection.wifi(manager);
        String token = Connection.prefs(this).getString("key", "");
        if (!Objects.equals(selected, network) || !token.equals(key)) {
            close();
            key = token;
            delay = 2000;
        }
        if (selected == null) {
            publish(false, false, null, "Ожидание Wi-Fi", null, 0);
            return;
        }
        try {
            if (connection == null) {
                network = selected;
                connection = Connection.open(this, selected, Connection.Endpoint.saved(Connection.prefs(this)));
                connection.exchange(new JSONObject().put("op", "hello").put("key", token));
            }
            Float measured = lux;
            JSONObject sample = new JSONObject().put("op", "sample")
                    .put("lux", measured == null ? JSONObject.NULL : (double) measured);
            if (getSystemService(android.os.PowerManager.class).isInteractive()) {
                int brightness = android.provider.Settings.System.getInt(getContentResolver(),
                        android.provider.Settings.System.SCREEN_BRIGHTNESS, -1);
                if (brightness >= 0 && brightness <= 255) {
                    sample.put("screen_brightness", Math.round(brightness * 100f / 255f));
                }
            }
            updateStatus(connection.exchange(sample));
            delay = 2000;
            schedule(HEARTBEAT);
        } catch (Exception error) {
            close();
            String detail = "Компьютер недоступен";
            if (error instanceof Connection.LocalNetworkException) detail = error.getMessage();
            if (error instanceof javax.net.ssl.SSLException) detail = "Проверьте сопряжение";
            if ("Требуется сопряжение".equals(error.getMessage())) detail = "Требуется повторное сопряжение";
            Log.d("LuxBridge", "Связь: " + error.getClass().getSimpleName() + ": " + error.getMessage());
            publish(false, false, null, detail, null, 0);
            schedule(delay);
            delay = Math.min(30000, delay * 2);
        }
    }

    private void updateStatus(JSONObject data) {
        Integer measured = data.isNull("lux") ? null : (int) Math.round(data.optDouble("lux"));
        boolean active = data.optBoolean("active");
        String detail = sensor == null ? "Датчик освещённости недоступен" :
                measured == null ? "Ожидание показаний датчика" : "Подключено по Wi-Fi";
        publish(true, active, data.optBoolean("auto"), detail, measured, data.optLong("revision"));
    }

    private void publish(boolean connected, boolean active, Boolean enabled, String detail, Integer measured, long revision) {
        if (stopped) return;
        Status previous = status;
        Status next = new Status(connected, active, enabled == null ? previous.auto : enabled, measured, detail, revision);
        status = next;
        main.post(() -> {
            if (stopped) return;
            if (connected && sensor != null && !sensorRunning) {
                sensorRunning = sensors.registerListener(this, sensor, 1000000);
            } else if (!connected && sensorRunning) {
                sensors.unregisterListener(this);
                sensorRunning = false;
                lux = null;
            }
            boolean keepCpu = connected && sensorRunning && sensor != null && !sensor.isWakeUpSensor()
                    && Boolean.TRUE.equals(next.auto) && Connection.prefs(this).getBoolean("keep_cpu", false);
            if (keepCpu && !awake.isHeld()) awake.acquire();
            if (!keepCpu && awake.isHeld()) awake.release();
            if (!next.sameScreen(previous)) {
                getSystemService(NotificationManager.class).notify(1, notification(detail));
                broadcast();
            }
        });
    }

    private Notification notification(String detail) {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, LightService.class).setAction(STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_lux).setContentTitle("LuxBridge")
                .setContentText(detail).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "Остановить", stop).build()).build();
    }

    private void broadcast() {
        LuxWidget.refresh(this);
        sendBroadcast(new Intent(CHANGED).setPackage(getPackageName()));
    }

    private void close() {
        if (connection != null) connection.close();
        connection = null;
        network = null;
    }

    @Override public void onDestroy() {
        stopped = true;
        if (started) manager.unregisterNetworkCallback(callback);
        sensors.unregisterListener(this);
        if (awake.isHeld()) awake.release();
        worker.removeCallbacksAndMessages(null);
        worker.post(this::close);
        thread.quitSafely();
        Status previous = status;
        status = new Status(false, false, previous.auto, null, "Передача остановлена", previous.revision);
        broadcast();
        super.onDestroy();
    }

    @Override public void onSensorChanged(SensorEvent event) {
        float value = event.values[0];
        if (Float.isFinite(value) && value >= 0 && value <= 1000000) {
            boolean first = lux == null;
            lux = value;
            if (first) worker.post(() -> schedule(0));
        }
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    @Override public IBinder onBind(Intent intent) { return null; }
}
