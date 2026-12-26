package org.auragram;

import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.text.TextUtils;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Shared hardware-backed AndroidKeyStore AES-256-GCM secret helper (API 23+).
 *
 * Strictly decoupled from Telegram and Remote MCP.
 * Distinguishes permanent corruption (AEADBadTagException / malformed payload -> "")
 * from transient KeyStore lock/unavailability (returns null so callers NEVER overwrite
 * existing v2: ciphertext with plaintext or wipe saved profiles/keys).
 */
public final class AuraSecretStore {

    public static final String PREFIX_V2 = "v2:";

    private AuraSecretStore() {
    }

    public static boolean isEncryptedV2(String stored) {
        return stored != null && stored.startsWith(PREFIX_V2);
    }

    /**
     * Returns true iff a v2: secret is stored in SharedPreferences and AndroidKeyStore
     * is transiently locked/unavailable right now (decryptV2 returns null).
     */
    public static boolean isSecretUnreadable(SharedPreferences prefs, String key, String alias) {
        if (prefs == null || TextUtils.isEmpty(key)) return false;
        String stored = prefs.getString(key, "");
        return isEncryptedV2(stored) && decryptV2(alias, stored) == null;
    }

    public static synchronized SecretKey getOrCreateKey(String alias) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || TextUtils.isEmpty(alias)) {
            return null;
        }
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(alias)) {
                KeyStore.Entry entry = ks.getEntry(alias, null);
                if (entry instanceof KeyStore.SecretKeyEntry) {
                    return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
                }
            }
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            kg.init(new KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
            )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
            return kg.generateKey();
        } catch (Throwable ignore) {
            return null;
        }
    }

    /**
     * Encrypts plaintext into "v2:<base64([ivLen, iv, ciphertext])>".
     * Returns null when AndroidKeyStore is unavailable (API < 23 or transient lock/failure).
     */
    public static String encryptV2(String alias, String plain) {
        if (plain == null) return "";
        if (plain.isEmpty()) return "";
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || TextUtils.isEmpty(alias)) {
            return null;
        }
        try {
            SecretKey key = getOrCreateKey(alias);
            if (key == null) return null;
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = c.getIV();
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[1 + iv.length + ct.length];
            out[0] = (byte) iv.length;
            System.arraycopy(iv, 0, out, 1, iv.length);
            System.arraycopy(ct, 0, out, 1 + iv.length, ct.length);
            return PREFIX_V2 + Base64.encodeToString(out, Base64.NO_WRAP);
        } catch (Throwable ignore) {
            return null;
        }
    }

    /**
     * Decrypts "v2:..." ciphertext using AndroidKeyStore AES-256-GCM.
     * - Returns "" if stored is null/empty or permanently corrupted (AEADBadTagException / bad format).
     * - Returns stored unchanged if it does not start with "v2:" (legacy plaintext).
     * - Returns null on transient KeyStore failure for a "v2:" value so callers never wipe data.
     */
    public static String decryptV2(String alias, String stored) {
        if (TextUtils.isEmpty(stored)) return "";
        if (!stored.startsWith(PREFIX_V2)) return stored;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || TextUtils.isEmpty(alias)) {
            return null;
        }
        try {
            SecretKey key = getOrCreateKey(alias);
            if (key == null) return null;
            byte[] raw = Base64.decode(stored.substring(PREFIX_V2.length()), Base64.NO_WRAP);
            if (raw.length < 14) return "";
            int ivLen = raw[0] & 0xFF;
            if (ivLen < 8 || ivLen > 32 || raw.length <= 1 + ivLen) return "";
            byte[] iv = new byte[ivLen];
            byte[] ct = new byte[raw.length - 1 - ivLen];
            System.arraycopy(raw, 1, iv, 0, ivLen);
            System.arraycopy(raw, 1 + ivLen, ct, 0, ct.length);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            return new String(c.doFinal(ct), StandardCharsets.UTF_8);
        } catch (AEADBadTagException | IllegalArgumentException permanent) {
            return "";
        } catch (Throwable transientErr) {
            return null;
        }
    }

    /**
     * Reads a secret string from SharedPreferences, transparently migrating legacy plaintext
     * to hardware-backed v2: AES-256-GCM on API 23+.
     * Returns null on transient KeyStore unavailability when the stored value is encrypted.
     */
    public static String readPrefSecret(SharedPreferences prefs, String key, String alias) {
        if (prefs == null || TextUtils.isEmpty(key)) return "";
        String stored = prefs.getString(key, "");
        if (TextUtils.isEmpty(stored)) return "";
        if (isEncryptedV2(stored)) {
            return decryptV2(alias, stored);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            String enc = encryptV2(alias, stored);
            if (isEncryptedV2(enc)) {
                prefs.edit().putString(key, enc).apply();
            }
        }
        return stored;
    }

    /**
     * Writes a secret string to SharedPreferences encrypted with AndroidKeyStore v2: on API 23+.
     * Refuses to overwrite an existing v2: value with plaintext if KeyStore is temporarily locked.
     */
    public static boolean writePrefSecret(SharedPreferences prefs, String key, String alias, String plain) {
        if (prefs == null || TextUtils.isEmpty(key)) return false;
        if (TextUtils.isEmpty(plain)) {
            prefs.edit().remove(key).apply();
            return true;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            String enc = encryptV2(alias, plain);
            if (isEncryptedV2(enc)) {
                prefs.edit().putString(key, enc).apply();
                return true;
            }
            // KeyStore unavailable: never downgrade an existing v2: secret to plaintext!
            String existing = prefs.getString(key, "");
            if (isEncryptedV2(existing)) {
                return false;
            }
        }
        prefs.edit().putString(key, plain).apply();
        return true;
    }
}
