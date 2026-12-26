package navigram.security;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * SharedPreferences + AES-256-GCM (Android Keystore) secret store.
 * Never crashes and never falls back to plaintext when a Keystore key is invalidated or corrupted:
 * clears the broken field and sets {@code needReauth = true}.
 */
public final class SecureConfigStore {

    public static final String PREFS_NAME = "navi_secure_config";
    public static final String KEY_ALIAS = "navigram_v6_master_aes256";
    private static final String ENC_PREFIX = "v1:";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_IV_LEN = 12;
    private static final int GCM_TAG_BITS = 128;

    public static final String KEY_BRIDGE_TOKEN = "sec_bridge_token";
    public static final String KEY_GEMINI_API_KEY = "sec_gemini_api_key";
    public static final String KEY_OPENROUTER_API_KEY = "sec_openrouter_api_key";
    public static final String KEY_NEED_REAUTH = "need_reauth";

    public static final String KEY_CONNECTION_PROFILE = "connection_profile";
    public static final String KEY_LAN_URL = "lan_bridge_url";
    public static final String KEY_CLOUD_URL = "cloud_bridge_url";
    public static final String KEY_ACTIVE_ROLE = "active_role";
    public static final String KEY_NOTIF_BRIDGE_ENABLED = "notif_bridge_enabled";
    public static final String KEY_NOTIF_ALLOWLIST = "notif_allowlist_csv";
    public static final String KEY_FLOATING_AGENT_ENABLED = "floating_agent_enabled";
    public static final String KEY_MOCK_MODE_ENABLED = "mock_mode_enabled";

    public static final String DEFAULT_ALLOWLIST_CSV =
            "com.whatsapp,com.whatsapp.w4b,com.viber.voip,org.thoughtcrime.securesms,"
                    + "com.google.android.apps.messaging,com.android.mms";

    public interface KeyValueStore {
        String getString(String key, String defValue);
        boolean getBoolean(String key, boolean defValue);
        void putString(String key, String value);
        void putBoolean(String key, boolean value);
        void remove(String key);
        void clear();
    }

    public interface KeyProvider {
        SecretKey getOrCreateKey() throws GeneralSecurityException;
        void deleteKey();
    }

    private static final class SharedPreferencesStore implements KeyValueStore {
        private final SharedPreferences prefs;

        SharedPreferencesStore(Context context) {
            this.prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        }

        @Override
        public String getString(String key, String defValue) {
            return prefs.getString(key, defValue);
        }

        @Override
        public boolean getBoolean(String key, boolean defValue) {
            return prefs.getBoolean(key, defValue);
        }

        @Override
        public void putString(String key, String value) {
            prefs.edit().putString(key, value).apply();
        }

        @Override
        public void putBoolean(String key, boolean value) {
            prefs.edit().putBoolean(key, value).apply();
        }

        @Override
        public void remove(String key) {
            prefs.edit().remove(key).apply();
        }

        @Override
        @SuppressLint("ApplySharedPref")
        public void clear() {
            prefs.edit().clear().commit();
        }
    }

    private static final class AndroidKeystoreKeyProvider implements KeyProvider {
        private static final String ANDROID_KEYSTORE = "AndroidKeyStore";

        @Override
        public SecretKey getOrCreateKey() throws GeneralSecurityException {
            try {
                KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
                ks.load(null);
                if (ks.containsAlias(KEY_ALIAS)) {
                    KeyStore.Entry entry = ks.getEntry(KEY_ALIAS, null);
                    if (entry instanceof KeyStore.SecretKeyEntry) {
                        return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
                    }
                }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
                    throw new GeneralSecurityException("Android Keystore AES-GCM requires API 23+");
                }
                return generateKeyApi23();
            } catch (GeneralSecurityException e) {
                throw e;
            } catch (Exception e) {
                throw new GeneralSecurityException("Keystore error: " + e.getMessage(), e);
            }
        }

        @TargetApi(Build.VERSION_CODES.M)
        private static SecretKey generateKeyApi23() throws GeneralSecurityException {
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
            KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
            )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build();
            kg.init(spec);
            return kg.generateKey();
        }

        @Override
        public void deleteKey() {
            try {
                KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
                ks.load(null);
                if (ks.containsAlias(KEY_ALIAS)) {
                    ks.deleteEntry(KEY_ALIAS);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static volatile SecureConfigStore instance;

    private final KeyValueStore store;
    private final KeyProvider keyProvider;
    private final SecureRandom secureRandom = new SecureRandom();
    private final ConcurrentHashMap<String, String> stringCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Boolean> boolCache = new ConcurrentHashMap<>();
    private final AtomicBoolean warmed = new AtomicBoolean(false);

    public SecureConfigStore(KeyValueStore store, KeyProvider keyProvider) {
        this.store = store;
        this.keyProvider = keyProvider;
    }

    public static SecureConfigStore getInstance(Context context) {
        if (instance == null) {
            synchronized (SecureConfigStore.class) {
                if (instance == null) {
                    instance = new SecureConfigStore(
                            new SharedPreferencesStore(context),
                            new AndroidKeystoreKeyProvider()
                    );
                }
            }
        }
        return instance;
    }

    /**
     * Call from a background thread to hydrate the lock-free cache before UI reads.
     */
    public synchronized void warmUp() {
        stringCache.put(KEY_CONNECTION_PROFILE, safeStr(store.getString(KEY_CONNECTION_PROFILE, ConnectionProfile.LOCAL.getId())));
        stringCache.put(KEY_LAN_URL, safeStr(store.getString(KEY_LAN_URL, "")));
        stringCache.put(KEY_CLOUD_URL, safeStr(store.getString(KEY_CLOUD_URL, "")));
        stringCache.put(KEY_ACTIVE_ROLE, safeStr(store.getString(KEY_ACTIVE_ROLE, "standard")));
        stringCache.put(KEY_NOTIF_ALLOWLIST, safeStr(store.getString(KEY_NOTIF_ALLOWLIST, DEFAULT_ALLOWLIST_CSV)));
        boolCache.put(KEY_NEED_REAUTH, store.getBoolean(KEY_NEED_REAUTH, false));
        boolCache.put(KEY_NOTIF_BRIDGE_ENABLED, store.getBoolean(KEY_NOTIF_BRIDGE_ENABLED, false));
        boolCache.put(KEY_FLOATING_AGENT_ENABLED, store.getBoolean(KEY_FLOATING_AGENT_ENABLED, true));
        boolCache.put(KEY_MOCK_MODE_ENABLED, store.getBoolean(KEY_MOCK_MODE_ENABLED, false));

        stringCache.put(KEY_BRIDGE_TOKEN, readSecretSync(KEY_BRIDGE_TOKEN));
        stringCache.put(KEY_GEMINI_API_KEY, readSecretSync(KEY_GEMINI_API_KEY));
        stringCache.put(KEY_OPENROUTER_API_KEY, readSecretSync(KEY_OPENROUTER_API_KEY));
        warmed.set(true);
    }

    public boolean isWarmed() {
        return warmed.get();
    }

    public synchronized boolean setSecretSync(String key, String plaintext) {
        String clean = plaintext == null ? "" : plaintext.trim();
        if (clean.isEmpty()) {
            store.remove(key);
            stringCache.put(key, "");
            return true;
        }
        try {
            SecretKey secretKey = keyProvider.getOrCreateKey();
            byte[] iv = new byte[GCM_IV_LEN];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(clean.getBytes(StandardCharsets.UTF_8));
            String encoded = ENC_PREFIX + toHex(iv) + ":" + toHex(ciphertext);
            store.putString(key, encoded);
            stringCache.put(key, clean);
            return true;
        } catch (AEADBadTagException e) {
            handleKeyFailure(key);
            return false;
        } catch (GeneralSecurityException | RuntimeException e) {
            handleKeyFailure(key);
            return false;
        }
    }

    public synchronized String readSecretSync(String key) {
        String stored = store.getString(key, null);
        if (stored == null || stored.isEmpty()) {
            stringCache.put(key, "");
            return "";
        }
        if (!stored.startsWith(ENC_PREFIX)) {
            handleKeyFailure(key);
            return "";
        }
        String rest = stored.substring(ENC_PREFIX.length());
        int sep = rest.indexOf(':');
        if (sep <= 0 || sep >= rest.length() - 1) {
            handleKeyFailure(key);
            return "";
        }
        try {
            byte[] iv = fromHex(rest.substring(0, sep));
            byte[] ciphertext = fromHex(rest.substring(sep + 1));
            SecretKey secretKey = keyProvider.getOrCreateKey();
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] plain = cipher.doFinal(ciphertext);
            String result = new String(plain, StandardCharsets.UTF_8);
            Arrays.fill(plain, (byte) 0);
            stringCache.put(key, result);
            return result;
        } catch (AEADBadTagException e) {
            handleKeyFailure(key);
            return "";
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            handleKeyFailure(key);
            return "";
        }
    }

    private void handleKeyFailure(String brokenKey) {
        store.remove(brokenKey);
        stringCache.put(brokenKey, "");
        store.putBoolean(KEY_NEED_REAUTH, true);
        boolCache.put(KEY_NEED_REAUTH, true);
    }

    public void clearNeedReauth() {
        store.putBoolean(KEY_NEED_REAUTH, false);
        boolCache.put(KEY_NEED_REAUTH, false);
    }

    public boolean isNeedReauth() {
        Boolean cached = boolCache.get(KEY_NEED_REAUTH);
        return cached != null ? cached : false;
    }

    public String getBridgeTokenCached() {
        return safeStr(stringCache.get(KEY_BRIDGE_TOKEN));
    }

    public String getGeminiApiKeyCached() {
        return safeStr(stringCache.get(KEY_GEMINI_API_KEY));
    }

    public String getOpenRouterApiKeyCached() {
        return safeStr(stringCache.get(KEY_OPENROUTER_API_KEY));
    }

    public ConnectionProfile getConnectionProfile() {
        String id = stringCache.get(KEY_CONNECTION_PROFILE);
        return ConnectionProfile.fromId(id);
    }

    public void setConnectionProfile(ConnectionProfile profile) {
        ConnectionProfile p = profile == null ? ConnectionProfile.LOCAL : profile;
        store.putString(KEY_CONNECTION_PROFILE, p.getId());
        stringCache.put(KEY_CONNECTION_PROFILE, p.getId());
    }

    public String getLanBridgeUrl() {
        return safeStr(stringCache.get(KEY_LAN_URL));
    }

    public void setLanBridgeUrl(String url) {
        String v = safeStr(url);
        store.putString(KEY_LAN_URL, v);
        stringCache.put(KEY_LAN_URL, v);
    }

    public String getCloudBridgeUrl() {
        return safeStr(stringCache.get(KEY_CLOUD_URL));
    }

    public void setCloudBridgeUrl(String url) {
        String v = safeStr(url);
        store.putString(KEY_CLOUD_URL, v);
        stringCache.put(KEY_CLOUD_URL, v);
    }

    public String getActiveBridgeUrl() {
        ConnectionProfile p = getConnectionProfile();
        if (p == ConnectionProfile.LAN) {
            return getLanBridgeUrl();
        }
        if (p == ConnectionProfile.CLOUD) {
            return getCloudBridgeUrl();
        }
        return ConnectionProfile.DEFAULT_LOCAL_URL;
    }

    public String getActiveRoleId() {
        String role = safeStr(stringCache.get(KEY_ACTIVE_ROLE));
        return role.isEmpty() ? "standard" : role;
    }

    public void setActiveRoleId(String roleId) {
        String clean = safeStr(roleId);
        if (clean.isEmpty()) {
            clean = "standard";
        }
        store.putString(KEY_ACTIVE_ROLE, clean);
        stringCache.put(KEY_ACTIVE_ROLE, clean);
    }

    public boolean isNotificationBridgeEnabled() {
        Boolean v = boolCache.get(KEY_NOTIF_BRIDGE_ENABLED);
        return v != null && v;
    }

    public void setNotificationBridgeEnabled(boolean enabled) {
        store.putBoolean(KEY_NOTIF_BRIDGE_ENABLED, enabled);
        boolCache.put(KEY_NOTIF_BRIDGE_ENABLED, enabled);
    }

    public Set<String> getNotificationAllowlist() {
        String csv = stringCache.get(KEY_NOTIF_ALLOWLIST);
        if (csv == null) {
            csv = DEFAULT_ALLOWLIST_CSV;
        }
        if (csv.trim().isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> set = new LinkedHashSet<>();
        for (String part : csv.split(",")) {
            String p = part.trim();
            if (!p.isEmpty()) {
                set.add(p);
            }
        }
        return set;
    }

    public void setNotificationAllowlist(Set<String> packages) {
        StringBuilder sb = new StringBuilder();
        if (packages != null) {
            for (String p : packages) {
                if (p == null) continue;
                String clean = p.trim();
                if (clean.isEmpty()) continue;
                if (sb.length() > 0) sb.append(',');
                sb.append(clean);
            }
        }
        String csv = sb.toString();
        store.putString(KEY_NOTIF_ALLOWLIST, csv);
        stringCache.put(KEY_NOTIF_ALLOWLIST, csv);
    }

    public boolean isFloatingAgentEnabled() {
        Boolean v = boolCache.get(KEY_FLOATING_AGENT_ENABLED);
        return v == null || v;
    }

    public void setFloatingAgentEnabled(boolean enabled) {
        store.putBoolean(KEY_FLOATING_AGENT_ENABLED, enabled);
        boolCache.put(KEY_FLOATING_AGENT_ENABLED, enabled);
    }

    public boolean isMockModePreferred() {
        Boolean v = boolCache.get(KEY_MOCK_MODE_ENABLED);
        return v != null && v;
    }

    public void setMockModePreferred(boolean enabled) {
        store.putBoolean(KEY_MOCK_MODE_ENABLED, enabled);
        boolCache.put(KEY_MOCK_MODE_ENABLED, enabled);
    }

    public synchronized void wipeAll() {
        stringCache.clear();
        boolCache.clear();
        store.clear();
        keyProvider.deleteKey();
        warmed.set(false);
    }

    public static String safeStr(String s) {
        return s == null ? "" : s.trim();
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static byte[] fromHex(String hex) {
        if (hex == null || (hex.length() & 1) != 0) {
            throw new IllegalArgumentException("Invalid hex string");
        }
        int len = hex.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("Invalid hex character");
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
