package local.wud.monitor;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.KeyStoreException;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class ConnectionSettings {
    private static final String KEY_ALIAS = "wud-gateway-token";
    private static final String TOKEN = "token";
    private static final String IV = "token_iv";

    private final SharedPreferences preferences;

    ConnectionSettings(Context context) {
        preferences = context.getSharedPreferences("mobile-session", Context.MODE_PRIVATE);
    }

    String token() throws GeneralSecurityException {
        String encrypted = preferences.getString(TOKEN, "");
        if (encrypted.isEmpty()) {
            return "";
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        byte[] iv = Base64.decode(preferences.getString(IV, ""), Base64.NO_WRAP);
        cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, iv));
        cipher.updateAAD(WudHost.ORIGIN.getBytes(StandardCharsets.UTF_8));
        byte[] data = Base64.decode(encrypted, Base64.NO_WRAP);
        return new String(cipher.doFinal(data), StandardCharsets.UTF_8);
    }

    void save(String token) throws GeneralSecurityException {
        SharedPreferences.Editor editor = preferences.edit();
        if (token.isEmpty()) {
            editor.remove(TOKEN).remove(IV).apply();
            return;
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(true));
        cipher.updateAAD(WudHost.ORIGIN.getBytes(StandardCharsets.UTF_8));
        byte[] encrypted = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
        editor.putString(TOKEN, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .putString(IV, Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                .apply();
    }

    private SecretKey key(boolean create) throws GeneralSecurityException {
        try {
            KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
            keyStore.load(null);
            if (keyStore.containsAlias(KEY_ALIAS)) {
                return (SecretKey) keyStore.getKey(KEY_ALIAS, null);
            }
            if (!create) {
                throw new KeyStoreException("No saved token key");
            }
            KeyGenerator generator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build());
            return generator.generateKey();
        } catch (java.io.IOException e) {
            throw new KeyStoreException(e);
        }
    }
}
