package ru.luxbridge;

import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

final class PairingBackup {
    private PairingBackup() {}

    static byte[] exportFrom(SharedPreferences settings, char[] password) throws Exception {
        Connection.Endpoint endpoint = Connection.Endpoint.saved(settings);
        String key = settings.getString("key", "");
        validateKey(key);
        byte[] plain = new JSONObject().put("address", endpoint.address).put("port", endpoint.port)
                .put("pin", endpoint.pin).put("host", endpoint.host).put("key", key)
                .put("theme", settings.getString("theme", "system"))
                .put("accent", settings.getString("accent", "blue"))
                .put("keep_cpu", settings.getBoolean("keep_cpu", false))
                .toString().getBytes(StandardCharsets.UTF_8);
        try {
            return BackupCipher.seal(plain, password);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    static void importInto(SharedPreferences settings, InputStream stream, char[] password) throws Exception {
        if (stream == null) throw new IOException("Не удалось открыть файл");
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        for (int count; (count = stream.read(buffer)) != -1; ) {
            if (file.size() + count > BackupCipher.MAX_SIZE) {
                throw new IOException("Файл резервной копии слишком большой");
            }
            file.write(buffer, 0, count);
        }
        byte[] plain = BackupCipher.open(file.toByteArray(), password);
        try {
            JSONObject data = new JSONObject(new String(plain, StandardCharsets.UTF_8));
            Connection.Endpoint endpoint = new Connection.Endpoint(data.getString("address"), data.getInt("port"),
                    data.getString("pin"), data.getString("host"));
            String key = data.getString("key");
            validateKey(key);
            String theme = data.getString("theme");
            if (!"system".equals(theme) && !"light".equals(theme) && !"dark".equals(theme)) {
                throw new IOException("Неизвестная тема в резервной копии");
            }
            SharedPreferences.Editor editor = endpoint.write(settings.edit(), key);
            String accent = data.optString("accent", settings.getString("accent", "blue"));
            if (!editor.putString("theme", theme).putString("accent", AccentPalette.fromKey(accent).key)
                    .putBoolean("keep_cpu", data.getBoolean("keep_cpu")).commit()) {
                throw new IOException("Не удалось сохранить настройки");
            }
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    private static void validateKey(String key) throws IOException {
        if (!key.matches("[A-Za-z0-9_-]{43}")) throw new IOException("Неверный ключ сопряжения");
    }
}
