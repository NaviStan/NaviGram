package navigram.backup;

import android.content.Context;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

import navigram.security.ConnectionProfile;
import navigram.security.SecureConfigStore;
import navigram.storage.NaviDatabase;

/**
 * Portable password-encrypted backup manager (.navibak) using PBKDF2-HMAC-SHA256 + AES-256-GCM
 * + SHA-256 manifest verification + SAF streaming I/O (zero extra storage permissions).
 */
public final class PortableBackupManager {

    public static final byte[] MAGIC = "NAVIBAK6".getBytes(StandardCharsets.US_ASCII);
    public static final int FORMAT_VERSION = 1;
    public static final int SCHEMA_VERSION = NaviDatabase.DB_VERSION;
    public static final int PBKDF2_ITERATIONS = 120_000;
    public static final int SALT_LEN = 16;
    public static final int GCM_IV_LEN = 12;
    public static final int GCM_TAG_BITS = 128;
    public static final long MAX_BACKUP_BYTES = 64L * 1024L * 1024L;
    public static final int MIN_PASSWORD_LEN = 6;

    private static final String ENTRY_MANIFEST = "manifest.json";
    private static final String ENTRY_CONFIG = "config.json";
    private static final String ENTRY_DB = "navi_engine.db";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private PortableBackupManager() {
    }

    public static final class BackupResult {
        public final boolean ok;
        public final String message;
        public final int schemaVersion;
        public final long bytesProcessed;

        public BackupResult(boolean ok, String message, int schemaVersion, long bytesProcessed) {
            this.ok = ok;
            this.message = message;
            this.schemaVersion = schemaVersion;
            this.bytesProcessed = bytesProcessed;
        }
    }

    public static BackupResult exportToStream(Context ctx, OutputStream safOut, char[] password, boolean includeTokens) {
        return exportToStream(
                ctx.getCacheDir(),
                NaviDatabase.getInstance(ctx),
                SecureConfigStore.getInstance(ctx),
                safOut,
                password,
                includeTokens
        );
    }

    public static BackupResult exportToStream(File cacheDir, NaviDatabase db, SecureConfigStore store,
                                              OutputStream safOut, char[] password, boolean includeTokens) {
        if (password == null || password.length < MIN_PASSWORD_LEN) {
            return new BackupResult(false, "Password must be at least " + MIN_PASSWORD_LEN + " characters", SCHEMA_VERSION, 0);
        }
        File tempDb = new File(cacheDir, "navibak_snap_" + System.nanoTime() + ".db");
        try {
            if (!db.vacuumInto(tempDb) || !tempDb.exists()) {
                return new BackupResult(false, "Failed to snapshot navi_engine.db via VACUUM INTO", SCHEMA_VERSION, 0);
            }
            byte[] dbBytes = readFileBounded(tempDb, MAX_BACKUP_BYTES);
            JsonObject configObj = buildConfigSnapshot(db, store, includeTokens);
            byte[] configBytes = GSON.toJson(configObj).getBytes(StandardCharsets.UTF_8);

            JsonObject manifest = new JsonObject();
            manifest.addProperty("schema_version", SCHEMA_VERSION);
            manifest.addProperty("format_version", FORMAT_VERSION);
            manifest.addProperty("db_sha256", sha256Hex(dbBytes));
            manifest.addProperty("config_sha256", sha256Hex(configBytes));
            manifest.addProperty("created_at", System.currentTimeMillis());
            manifest.addProperty("includes_tokens", includeTokens);
            byte[] manifestBytes = GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8);

            byte[] zipBytes = buildZip(manifestBytes, configBytes, dbBytes);
            if (zipBytes.length > MAX_BACKUP_BYTES) {
                return new BackupResult(false, "Backup archive exceeds max allowed size", SCHEMA_VERSION, zipBytes.length);
            }

            byte[] salt = new byte[SALT_LEN];
            byte[] iv = new byte[GCM_IV_LEN];
            SecureRandom rng = new SecureRandom();
            rng.nextBytes(salt);
            rng.nextBytes(iv);

            byte[] cipherBytes = encryptGcm(zipBytes, password, salt, iv);
            DataOutputStream dos = new DataOutputStream(safOut);
            dos.write(MAGIC);
            dos.writeInt(FORMAT_VERSION);
            dos.writeInt(PBKDF2_ITERATIONS);
            dos.writeInt(salt.length);
            dos.write(salt);
            dos.writeInt(iv.length);
            dos.write(iv);
            dos.writeInt(cipherBytes.length);
            dos.write(cipherBytes);
            dos.flush();

            return new BackupResult(true, "Exported successfully", SCHEMA_VERSION, cipherBytes.length);
        } catch (Exception e) {
            return new BackupResult(false, e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(), SCHEMA_VERSION, 0);
        } finally {
            deleteQuietly(tempDb);
        }
    }

    public static BackupResult importFromStream(Context ctx, InputStream safIn, long declaredSize, char[] password) {
        return importFromStream(
                ctx.getCacheDir(),
                NaviDatabase.getInstance(ctx),
                SecureConfigStore.getInstance(ctx),
                safIn,
                declaredSize,
                password
        );
    }

    public static BackupResult importFromStream(File cacheDir, NaviDatabase db, SecureConfigStore store,
                                                InputStream safIn, long declaredSize, char[] password) {
        if (password == null || password.length < MIN_PASSWORD_LEN) {
            return new BackupResult(false, "Password must be at least " + MIN_PASSWORD_LEN + " characters", 0, 0);
        }
        if (declaredSize > MAX_BACKUP_BYTES) {
            return new BackupResult(false, "Backup file exceeds 64 MB safety limit", 0, declaredSize);
        }

        File stagedDir = new File(cacheDir, "navibak_import_" + System.nanoTime());
        File stagedDb = new File(stagedDir, ENTRY_DB);
        try {
            byte[] allEncrypted = readStreamBounded(safIn, MAX_BACKUP_BYTES);
            DataInputStream dis = new DataInputStream(new ByteArrayInputStream(allEncrypted));
            byte[] magicBuf = new byte[MAGIC.length];
            dis.readFully(magicBuf);
            if (!Arrays.equals(MAGIC, magicBuf)) {
                return new BackupResult(false, "Invalid .navibak header magic", 0, allEncrypted.length);
            }
            int formatVer = dis.readInt();
            if (formatVer != FORMAT_VERSION) {
                return new BackupResult(false, "Unsupported backup format version: " + formatVer, 0, allEncrypted.length);
            }
            int iterations = dis.readInt();
            if (iterations < 10_000 || iterations > 1_000_000) {
                return new BackupResult(false, "Invalid KDF iteration count", 0, allEncrypted.length);
            }
            int saltLen = dis.readInt();
            if (saltLen < 8 || saltLen > 64) {
                return new BackupResult(false, "Invalid salt length", 0, allEncrypted.length);
            }
            byte[] salt = new byte[saltLen];
            dis.readFully(salt);

            int ivLen = dis.readInt();
            if (ivLen != GCM_IV_LEN) {
                return new BackupResult(false, "Invalid GCM IV length", 0, allEncrypted.length);
            }
            byte[] iv = new byte[ivLen];
            dis.readFully(iv);

            int cipherLen = dis.readInt();
            if (cipherLen <= 0 || cipherLen > MAX_BACKUP_BYTES) {
                return new BackupResult(false, "Invalid encrypted payload size", 0, allEncrypted.length);
            }
            byte[] cipherBytes = new byte[cipherLen];
            dis.readFully(cipherBytes);

            byte[] zipBytes = decryptGcm(cipherBytes, password, salt, iv, iterations);
            byte[] manifestBytes = null;
            byte[] configBytes = null;
            byte[] dbBytes = null;
            long totalExtracted = 0;

            try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    String name = entry.getName();
                    if (name == null || name.contains("..") || name.contains("/") || name.contains("\\")) {
                        return new BackupResult(false, "Unsafe zip entry path rejected", 0, allEncrypted.length);
                    }
                    byte[] data = readStreamBounded(zis, MAX_BACKUP_BYTES - totalExtracted);
                    totalExtracted += data.length;
                    if (ENTRY_MANIFEST.equals(name)) {
                        manifestBytes = data;
                    } else if (ENTRY_CONFIG.equals(name)) {
                        configBytes = data;
                    } else if (ENTRY_DB.equals(name)) {
                        dbBytes = data;
                    }
                }
            }

            if (manifestBytes == null || configBytes == null || dbBytes == null) {
                return new BackupResult(false, "Incomplete .navibak archive", 0, allEncrypted.length);
            }

            JsonObject manifest = JsonParser.parseString(new String(manifestBytes, StandardCharsets.UTF_8)).getAsJsonObject();
            int schemaVer = manifest.has("schema_version") ? manifest.get("schema_version").getAsInt() : 0;
            if (schemaVer <= 0 || schemaVer > SCHEMA_VERSION) {
                return new BackupResult(false, "Unsupported DB schema version: " + schemaVer, schemaVer, allEncrypted.length);
            }
            String expectedDbHash = manifest.get("db_sha256").getAsString();
            String expectedCfgHash = manifest.get("config_sha256").getAsString();
            if (!sha256Hex(dbBytes).equalsIgnoreCase(expectedDbHash)) {
                return new BackupResult(false, "SHA-256 verification failed for navi_engine.db", schemaVer, allEncrypted.length);
            }
            if (!sha256Hex(configBytes).equalsIgnoreCase(expectedCfgHash)) {
                return new BackupResult(false, "SHA-256 verification failed for config.json", schemaVer, allEncrypted.length);
            }

            if (!stagedDir.exists() && !stagedDir.mkdirs()) {
                return new BackupResult(false, "Failed to create staging directory", schemaVer, allEncrypted.length);
            }
            try (FileOutputStream fos = new FileOutputStream(stagedDb)) {
                fos.write(dbBytes);
                fos.flush();
            }

            if (!db.closeAndReplaceDatabase(stagedDb)) {
                return new BackupResult(false, "Atomic DB replacement failed", schemaVer, allEncrypted.length);
            }

            JsonObject configObj = JsonParser.parseString(new String(configBytes, StandardCharsets.UTF_8)).getAsJsonObject();
            applyConfigSnapshot(db, store, configObj);

            return new BackupResult(true, "Imported successfully", schemaVer, allEncrypted.length);
        } catch (GeneralSecurityException e) {
            return new BackupResult(false, "Wrong password or tampered backup archive", 0, 0);
        } catch (Exception e) {
            return new BackupResult(false, e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(), 0, 0);
        } finally {
            deleteQuietly(stagedDb);
            deleteQuietly(stagedDir);
        }
    }

    private static JsonObject buildConfigSnapshot(NaviDatabase db, SecureConfigStore store, boolean includeTokens) {
        JsonObject o = new JsonObject();
        o.addProperty("connection_profile", store.getConnectionProfile().getId());
        o.addProperty("lan_bridge_url", store.getLanBridgeUrl());
        o.addProperty("cloud_bridge_url", store.getCloudBridgeUrl());
        o.addProperty("active_role", store.getActiveRoleId());
        o.addProperty("notif_bridge_enabled", store.isNotificationBridgeEnabled());
        o.addProperty("floating_agent_enabled", store.isFloatingAgentEnabled());

        JsonArray allow = new JsonArray();
        for (String pkg : store.getNotificationAllowlist()) {
            allow.add(pkg);
        }
        o.add("notif_allowlist", allow);

        JsonArray watchArr = new JsonArray();
        List<NaviDatabase.WatchlistEntry> entries = db.getAllWatchlist();
        for (NaviDatabase.WatchlistEntry e : entries) {
            JsonObject w = new JsonObject();
            w.addProperty("target_id", e.targetId);
            w.addProperty("username", e.username);
            w.addProperty("note", e.note);
            watchArr.add(w);
        }
        o.add("watchlist", watchArr);

        if (includeTokens) {
            JsonObject secrets = new JsonObject();
            secrets.addProperty("bridge_token", store.getBridgeTokenCached());
            secrets.addProperty("gemini_api_key", store.getGeminiApiKeyCached());
            secrets.addProperty("openrouter_api_key", store.getOpenRouterApiKeyCached());
            o.add("tokens", secrets);
        }
        return o;
    }

    private static void applyConfigSnapshot(NaviDatabase db, SecureConfigStore store, JsonObject o) {
        if (o.has("connection_profile")) {
            store.setConnectionProfile(ConnectionProfile.fromId(o.get("connection_profile").getAsString()));
        }
        if (o.has("lan_bridge_url")) {
            store.setLanBridgeUrl(o.get("lan_bridge_url").getAsString());
        }
        if (o.has("cloud_bridge_url")) {
            store.setCloudBridgeUrl(o.get("cloud_bridge_url").getAsString());
        }
        if (o.has("active_role")) {
            store.setActiveRoleId(o.get("active_role").getAsString());
        }
        if (o.has("notif_bridge_enabled")) {
            store.setNotificationBridgeEnabled(o.get("notif_bridge_enabled").getAsBoolean());
        }
        if (o.has("floating_agent_enabled")) {
            store.setFloatingAgentEnabled(o.get("floating_agent_enabled").getAsBoolean());
        }
        if (o.has("notif_allowlist") && o.get("notif_allowlist").isJsonArray()) {
            Set<String> pkgs = new LinkedHashSet<>();
            for (JsonElement el : o.getAsJsonArray("notif_allowlist")) {
                if (el.isJsonPrimitive()) {
                    pkgs.add(el.getAsString());
                }
            }
            store.setNotificationAllowlist(pkgs);
        }
        if (o.has("watchlist") && o.get("watchlist").isJsonArray()) {
            for (JsonElement el : o.getAsJsonArray("watchlist")) {
                if (el.isJsonObject()) {
                    JsonObject w = el.getAsJsonObject();
                    long tid = w.has("target_id") ? w.get("target_id").getAsLong() : 0L;
                    if (tid != 0L && !db.isInWatchlist(tid)) {
                        String u = w.has("username") ? w.get("username").getAsString() : "";
                        String n = w.has("note") ? w.get("note").getAsString() : "";
                        db.toggleWatchlist(tid, u, n);
                    }
                }
            }
        }
        if (o.has("tokens") && o.get("tokens").isJsonObject()) {
            JsonObject t = o.getAsJsonObject("tokens");
            if (t.has("bridge_token")) {
                store.setSecretSync(SecureConfigStore.KEY_BRIDGE_TOKEN, t.get("bridge_token").getAsString());
            }
            if (t.has("gemini_api_key")) {
                store.setSecretSync(SecureConfigStore.KEY_GEMINI_API_KEY, t.get("gemini_api_key").getAsString());
            }
            if (t.has("openrouter_api_key")) {
                store.setSecretSync(SecureConfigStore.KEY_OPENROUTER_API_KEY, t.get("openrouter_api_key").getAsString());
            }
        }
    }

    private static byte[] buildZip(byte[] manifest, byte[] config, byte[] db) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            writeEntry(zos, ENTRY_MANIFEST, manifest);
            writeEntry(zos, ENTRY_CONFIG, config);
            writeEntry(zos, ENTRY_DB, db);
        }
        return baos.toByteArray();
    }

    private static void writeEntry(ZipOutputStream zos, String name, byte[] data) throws IOException {
        ZipEntry e = new ZipEntry(name);
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    private static byte[] encryptGcm(byte[] plaintext, char[] password, byte[] salt, byte[] iv) throws GeneralSecurityException {
        SecretKeySpec key = deriveKey(password, salt, PBKDF2_ITERATIONS);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        return cipher.doFinal(plaintext);
    }

    private static byte[] decryptGcm(byte[] ciphertext, char[] password, byte[] salt, byte[] iv, int iterations) throws GeneralSecurityException {
        SecretKeySpec key = deriveKey(password, salt, iterations);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        return cipher.doFinal(ciphertext);
    }

    private static SecretKeySpec deriveKey(char[] password, byte[] salt, int iterations) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, 256);
        try {
            SecretKeyFactory skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] keyBytes = skf.generateSecret(spec).getEncoded();
            try {
                return new SecretKeySpec(keyBytes, "AES");
            } finally {
                Arrays.fill(keyBytes, (byte) 0);
            }
        } finally {
            spec.clearPassword();
        }
    }

    public static String sha256Hex(byte[] data) throws GeneralSecurityException {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(data);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static byte[] readFileBounded(File f, long maxBytes) throws IOException {
        try (FileInputStream fis = new FileInputStream(f)) {
            return readStreamBounded(fis, maxBytes);
        }
    }

    private static byte[] readStreamBounded(InputStream is, long maxBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = is.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) {
                throw new IOException("Stream exceeded maximum allowed backup size (" + maxBytes + " bytes)");
            }
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private static void deleteQuietly(File f) {
        try {
            if (f != null && f.exists()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        } catch (Exception ignored) {
        }
    }
}
