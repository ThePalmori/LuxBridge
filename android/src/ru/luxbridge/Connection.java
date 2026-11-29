package ru.luxbridge;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

final class Connection implements AutoCloseable {
    static final String PREFS = "luxbridge";
    final SSLSocket socket;
    final BufferedReader reader;
    final BufferedWriter writer;

    private Connection(SSLSocket socket) throws IOException {
        this.socket = socket;
        reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
    }

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static final class Endpoint {
        final String address, pin, host;
        final int port;

        Endpoint(String address, int port, String pin, String host) {
            if (!address.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}") || port < 1 || port > 65535
                    || !pin.matches("[0-9a-f]{64}") || !host.matches("[a-zA-Z0-9.-]{0,250}")) {
                throw new IllegalArgumentException("Неверный код сопряжения");
            }
            this.address = address;
            this.port = port;
            this.pin = pin;
            this.host = host;
        }

        static Endpoint saved(SharedPreferences settings) {
            return new Endpoint(settings.getString("address", ""), settings.getInt("port", 42861),
                    settings.getString("pin", ""), settings.getString("host", ""));
        }

        void save(SharedPreferences settings, String key) {
            write(settings.edit(), key).apply();
        }

        SharedPreferences.Editor write(SharedPreferences.Editor editor, String key) {
            return editor.putString("address", address).putInt("port", port).putString("pin", pin)
                    .putString("host", host).putString("key", key);
        }
    }

    static Network wifi(ConnectivityManager manager) {
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                return network;
            }
        }
        return null;
    }

    static Connection open(Context context, Network network, Endpoint endpoint) throws Exception {
        if (network == null) throw new LocalNetworkException("Подключите телефон к домашнему Wi-Fi.");
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        LinkProperties links = manager.getLinkProperties(network);
        if (links == null) throw new LocalNetworkException("Wi-Fi ещё не получил адрес. Попробуйте снова.");

        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, new TrustManager[]{new X509TrustManager() {
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            @Override public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
                throw new CertificateException();
            }
            @Override public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException();
                chain[0].checkValidity();
                try {
                    byte[] provided = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                    byte[] expected = new byte[32];
                    for (int index = 0; index < expected.length; index++) {
                        expected[index] = (byte) Integer.parseInt(endpoint.pin.substring(index * 2, index * 2 + 2), 16);
                    }
                    if (!MessageDigest.isEqual(expected, provided)) {
                        throw new CertificateException("Сертификат компьютера изменился");
                    }
                } catch (java.security.GeneralSecurityException error) {
                    throw new CertificateException(error);
                }
            }
        }}, null);

        IOException primary;
        InetAddress original = InetAddress.getByName(endpoint.address);
        try {
            return dial(links, ssl, endpoint.port, original);
        } catch (IOException error) {
            primary = error;
        }
        if (!endpoint.host.isEmpty()) {
            try {
                for (InetAddress address : InetAddress.getAllByName(endpoint.host)) {
                    if (address.equals(original) || !local(address, links)) continue;
                    try {
                        return dial(links, ssl, endpoint.port, address);
                    } catch (IOException error) {
                        primary.addSuppressed(error);
                    }
                }
            } catch (UnknownHostException error) {
                primary.addSuppressed(error);
            }
        }
        throw primary;
    }

    static String pairingError(Exception error, Endpoint endpoint) {
        if ("Требуется сопряжение".equals(error.getMessage())) {
            return "Код истёк или уже использован. Обновите QR-код на компьютере.";
        }
        if (error instanceof javax.net.ssl.SSLException) {
            return "Не удалось проверить сертификат компьютера. Проверьте дату на устройствах и обновите QR-код.";
        }
        if (error instanceof LocalNetworkException) return error.getMessage();
        return "Компьютер " + endpoint.address + ":" + endpoint.port
                + " недоступен. Проверьте в VPN разрешение доступа к локальной сети.";
    }

    static final class LocalNetworkException extends IOException {
        LocalNetworkException(String message) { super(message); }
    }

    private static Connection dial(LinkProperties links, SSLContext ssl, int port,
                                   InetAddress target) throws IOException {
        if (!local(target, links)) {
            throw new LocalNetworkException("Адрес компьютера вне текущей Wi-Fi сети. Выберите Wi-Fi адрес в LuxBridge на ПК.");
        }
        // Only accept destinations on the attached LAN and let Android enforce its VPN policy.
        Socket raw = new Socket();
        try {
            raw.connect(new InetSocketAddress(target, port), 2200);
            raw.setSoTimeout(5200);
            SSLSocket socket = (SSLSocket) ssl.getSocketFactory().createSocket(raw, target.getHostAddress(), port, true);
            socket.startHandshake();
            return new Connection(socket);
        } catch (IOException error) {
            raw.close();
            throw error;
        }
    }

    private static boolean local(InetAddress target, LinkProperties links) {
        if (!(target instanceof Inet4Address)
                || (!target.isSiteLocalAddress() && !target.isLinkLocalAddress())) return false;
        for (LinkAddress link : links.getLinkAddresses()) {
            if (!(link.getAddress() instanceof Inet4Address)) continue;
            byte[] local = link.getAddress().getAddress(), remote = target.getAddress();
            int mask = link.getPrefixLength() == 0 ? 0 : -1 << (32 - link.getPrefixLength());
            int difference = 0;
            for (int index = 0; index < 4; index++) {
                difference = (difference << 8) | ((local[index] ^ remote[index]) & 255);
            }
            if ((difference & mask) == 0) return true;
        }
        return false;
    }

    JSONObject exchange(JSONObject message) throws Exception {
        writer.write(message.toString());
        writer.newLine();
        writer.flush();
        StringBuilder reply = new StringBuilder();
        for (int ch; (ch = reader.read()) != -1; ) {
            if (ch == '\n') {
                JSONObject data = new JSONObject(reply.toString());
                if (!data.optBoolean("ok")) throw new IOException(data.optString("error", "Ошибка связи"));
                return data;
            }
            if (reply.length() == 2048) throw new IOException("Некорректный ответ компьютера");
            reply.append((char) ch);
        }
        throw new IOException("Компьютер закрыл соединение");
    }

    @Override public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {}
    }
}
