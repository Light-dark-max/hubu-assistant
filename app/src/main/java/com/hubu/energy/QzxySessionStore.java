package com.hubu.energy;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Persists the account session and the minimum state needed to recover an active device order. */
final class QzxySessionStore {
    private static final String ALIAS = "hubu.qzxy.session.v1";
    private static final String FIELD = "session";
    private final SharedPreferences prefs;
    private int revision;

    QzxySessionStore(Context context) {
        prefs = context.getSharedPreferences("qzxy_private", Context.MODE_PRIVATE);
    }

    QzxyApi.Session load() {
        String token = prefs.getString(FIELD, "");
        if (token.isEmpty()) return null;
        try {
            String[] parts = token.split(":", -1);
            if (parts.length != 2) throw new IllegalArgumentException();
            SecretKey key = key(false);
            if (key == null) throw new IllegalStateException();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
            byte[] bytes = cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP));
            try {
                JSONObject value = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                return new QzxyApi.Session(value.getString("phone"), value.getString("code"), value.getString("user"),
                        value.getString("account"), value.getString("project"));
            } finally { java.util.Arrays.fill(bytes, (byte) 0); }
        } catch (Exception e) {
            clear();
            return null;
        }
    }

    synchronized int revision() { return revision; }

    boolean save(QzxyApi.Session session, int expected) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            JSONObject value = new JSONObject().put("phone", session.phone).put("code", session.code)
                    .put("user", session.user).put("account", session.account).put("project", session.project);
            byte[] bytes = value.toString().getBytes(StandardCharsets.UTF_8);
            try {
                String token = Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":"
                        + Base64.encodeToString(cipher.doFinal(bytes), Base64.NO_WRAP);
                synchronized (this) {
                    return expected == revision && prefs.edit().putString(FIELD, token).commit();
                }
            } finally { java.util.Arrays.fill(bytes, (byte) 0); }
        } catch (Exception e) { return false; }
    }

    synchronized void clear() {
        revision++;
        prefs.edit().remove(FIELD).remove("active_device").remove("active_hair_order").apply();
    }

    synchronized void clearSession() {
        revision++;
        prefs.edit().remove(FIELD).apply();
    }

    String active(QzxyApi.Session account) {
        String value = prefs.getString("active_device", "");
        String owner = account.project + ":" + account.account + ":";
        return value.startsWith(owner) ? QzxyApi.canonicalMac(value.substring(owner.length())) : "";
    }

    boolean markActive(QzxyApi.Session account, String mac) {
        return prefs.edit().putString("active_device", account.project + ":" + account.account + ":" + mac)
                .remove("active_hair_order").commit();
    }

    boolean rememberHairOrder(QzxyApi.Session account, String mac, String order) {
        return mac.equals(active(account)) && QzxyApi.hairOrderId(order)
                && prefs.edit().putString("active_hair_order", order).commit();
    }

    String hairOrder(QzxyApi.Session account, String mac) {
        if (!mac.equals(active(account))) return "";
        String order = prefs.getString("active_hair_order", "");
        return QzxyApi.hairOrderId(order) ? order : "";
    }

    void clearActive() { prefs.edit().remove("active_device").remove("active_hair_order").apply(); }

    private SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null || !create) return existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
}
