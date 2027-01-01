package com.winlator.ai;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** OpenAI-compatible API configuration. The key is AES/GCM encrypted with Android Keystore. */
public final class AiApiConfig {
    public static final String DEFAULT_ENDPOINT = "https://api.deepseek.com/v1";
    public static final String DEFAULT_MODEL = "deepseek-chat";
    private static final String PREFS = "ai_api_config";
    private static final String KEY_ENDPOINT = "endpoint";
    private static final String KEY_MODEL = "model";
    private static final String KEY_CIPHER = "api_key_cipher";
    private static final String KEY_VERIFIED = "verified";
    private static final String ALIAS = "winlator_ai_api_key_v1";
    private static volatile String cachedKey;

    private AiApiConfig() {}

    public static String endpoint(Context context) {
        String value = prefs(context).getString(KEY_ENDPOINT, DEFAULT_ENDPOINT);
        return value == null || value.trim().isEmpty() ? DEFAULT_ENDPOINT : value.trim();
    }

    public static String model(Context context) {
        String value = prefs(context).getString(KEY_MODEL, DEFAULT_MODEL);
        return value == null || value.trim().isEmpty() ? DEFAULT_MODEL : value.trim();
    }

    public static String apiKey(Context context) {
        if (cachedKey != null) return cachedKey;
        String cipherText = prefs(context).getString(KEY_CIPHER, null);
        if (cipherText == null || cipherText.isEmpty()) return null;
        try {
            String[] parts = cipherText.split(":", 2);
            if (parts.length != 2) return null;
            byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
            byte[] data = Base64.decode(parts[1], Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getKey(false), new GCMParameterSpec(128, iv));
            cachedKey = new String(cipher.doFinal(data), StandardCharsets.UTF_8);
            return cachedKey;
        }
        catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean hasKey(Context context) {
        String key = apiKey(context);
        return key != null && !key.trim().isEmpty();
    }

    public static boolean isVerified(Context context) {
        return prefs(context).getBoolean(KEY_VERIFIED, false);
    }

    public static boolean isReady(Context context) {
        return hasKey(context) && isVerified(context);
    }

    public static void save(Context context, String key, String endpoint, String model) {
        SharedPreferences.Editor editor = prefs(context).edit();
        cachedKey = null;
        if (key != null && !key.trim().isEmpty()) {
            try {
                editor.putString(KEY_CIPHER, encrypt(key.trim()));
            }
            catch (Throwable ignored) {
                // Do not store an unencrypted key.
            }
        }
        if (endpoint != null && !endpoint.trim().isEmpty()) {
            editor.putString(KEY_ENDPOINT, endpoint.trim());
        }
        if (model != null && !model.trim().isEmpty()) {
            editor.putString(KEY_MODEL, model.trim());
        }
        editor.putBoolean(KEY_VERIFIED, false).apply();
    }

    public static void setVerified(Context context, boolean verified) {
        prefs(context).edit().putBoolean(KEY_VERIFIED, verified).apply();
    }

    public static void clear(Context context) {
        cachedKey = null;
        prefs(context).edit().clear().apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String encrypt(String plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getKey(true));
        byte[] iv = cipher.getIV();
        byte[] data = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(iv, Base64.NO_WRAP) + ":"
            + Base64.encodeToString(data, Base64.NO_WRAP);
    }

    private static SecretKey getKey(boolean create) throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (keyStore.containsAlias(ALIAS)) {
            return ((KeyStore.SecretKeyEntry)keyStore.getEntry(ALIAS, null)).getSecretKey();
        }
        if (!create) return null;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build());
        return generator.generateKey();
    }
}
