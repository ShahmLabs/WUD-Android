package local.wud.monitor;

import android.content.Context;
import android.util.AtomicFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import javax.net.ssl.HttpsURLConnection;

final class WudHost {
    static final String ORIGIN = "https://pc.example.invalid:9445";
    private static final int MAX_UI_BYTES = 512 * 1024;

    static final class Rejected extends IOException {
        final int status;

        Rejected(int status) {
            super("WUD HTTP " + status);
            this.status = status;
        }
    }

    static final class Dashboard {
        final String html;
        final String cookie;

        Dashboard(byte[] body, String cookie) {
            html = new String(body, StandardCharsets.UTF_8);
            this.cookie = cookie;
        }
    }

    static Dashboard connect(Context context, String token) throws IOException, JSONException {
        HttpsURLConnection session = open("/api/session", token, 7000);
        String cookie;
        try {
            session.setRequestMethod("POST");
            requireSuccess(session);
            cookie = session.getHeaderField("Set-Cookie");
            if (cookie == null || !cookie.startsWith("wud_session=")) {
                throw new IOException("WUD session missing");
            }
        } finally {
            session.disconnect();
        }

        AtomicFile cache = cache(context);
        byte[] current = readCache(cache);
        for (int attempt = 0; attempt < 2; attempt++) {
            String digest = json("/api/frontend", token, 7000).getString("sha256");
            if (!digest.matches("[0-9a-f]{64}")) {
                throw new IOException("Invalid dashboard hash");
            }
            if (current != null && digest.equals(sha256(current))) {
                return new Dashboard(current, cookie);
            }
            byte[] next;
            try {
                next = read("/?sha256=" + digest, token, 7000, MAX_UI_BYTES);
            } catch (Rejected e) {
                if (e.status != 409) throw e;
                continue;
            }
            if (!digest.equals(sha256(next))) {
                throw new IOException("Dashboard failed integrity check");
            }
            FileOutputStream output = cache.startWrite();
            try {
                output.write(next);
                cache.finishWrite(output);
            } catch (IOException e) {
                cache.failWrite(output);
                throw e;
            }
            return new Dashboard(next, cookie);
        }
        throw new IOException("Dashboard changed during download");
    }

    static String cachedHtml(Context context) {
        byte[] data = readCache(cache(context));
        return data == null ? null : new String(data, StandardCharsets.UTF_8);
    }

    static void clearCache(Context context) {
        cache(context).delete();
    }

    static JSONObject json(String path, String token, int timeout) throws IOException, JSONException {
        return new JSONObject(new String(read(path, token, timeout, 4096), StandardCharsets.UTF_8));
    }

    private static byte[] read(String path, String token, int timeout, int maximum) throws IOException {
        HttpsURLConnection connection = open(path, token, timeout);
        try {
            requireSuccess(connection);
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > maximum) throw new IOException("WUD response too large");
                    output.write(buffer, 0, count);
                }
                return output.toByteArray();
            }
        } finally {
            connection.disconnect();
        }
    }

    private static HttpsURLConnection open(String path, String token, int timeout) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(ORIGIN + path).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(7000);
        connection.setReadTimeout(timeout);
        connection.setUseCaches(false);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        return connection;
    }

    private static void requireSuccess(HttpsURLConnection connection) throws IOException {
        int status = connection.getResponseCode();
        if (status != 200) throw new Rejected(status);
    }

    private static AtomicFile cache(Context context) {
        return new AtomicFile(new File(context.getFilesDir(), "wud-dashboard.html"));
    }

    private static byte[] readCache(AtomicFile cache) {
        try {
            return cache.readFully();
        } catch (IOException e) {
            return null;
        }
    }

    private static String sha256(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            char[] result = new char[digest.length * 2];
            String hex = "0123456789abcdef";
            for (int i = 0; i < digest.length; i++) {
                int value = digest[i] & 0xff;
                result[2 * i] = hex.charAt(value >> 4);
                result[2 * i + 1] = hex.charAt(value & 15);
            }
            return new String(result);
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
