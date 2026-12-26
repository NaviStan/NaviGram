package navigram;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

import navigram.backup.PortableBackupManager;
import navigram.backup.PortableBackupManager.BackupResult;
import navigram.security.ConnectionProfile;
import navigram.security.SecureConfigStore;
import navigram.storage.NaviDatabase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PortableBackupManagerTest {

    private static final class InMemoryStore implements SecureConfigStore.KeyValueStore {
        final Map<String, Object> map = new HashMap<>();
        @Override public String getString(String key, String defValue) { return map.containsKey(key) ? (String) map.get(key) : defValue; }
        @Override public boolean getBoolean(String key, boolean defValue) { return map.containsKey(key) ? (Boolean) map.get(key) : defValue; }
        @Override public void putString(String key, String value) { map.put(key, value); }
        @Override public void putBoolean(String key, boolean value) { map.put(key, value); }
        @Override public void remove(String key) { map.remove(key); }
        @Override public void clear() { map.clear(); }
    }

    private File tempDir;
    private File cacheDir;
    private PythonSqliteTestBackend srcBackend;
    private PythonSqliteTestBackend dstBackend;
    private NaviDatabase srcDb;
    private NaviDatabase dstDb;
    private SecureConfigStore srcStore;
    private SecureConfigStore dstStore;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("navibak_test_").toFile();
        cacheDir = new File(tempDir, "cache");
        //noinspection ResultOfMethodCallIgnored
        cacheDir.mkdirs();

        KeyGenerator kg = KeyGenerator.getInstance("AES");
        kg.init(256);
        SecretKey key = kg.generateKey();
        SecureConfigStore.KeyProvider kp = new SecureConfigStore.KeyProvider() {
            @Override public SecretKey getOrCreateKey() { return key; }
            @Override public void deleteKey() {}
        };

        srcBackend = new PythonSqliteTestBackend(new File(tempDir, "src.db"));
        dstBackend = new PythonSqliteTestBackend(new File(tempDir, "dst.db"));
        srcDb = new NaviDatabase(srcBackend);
        dstDb = new NaviDatabase(dstBackend);
        srcStore = new SecureConfigStore(new InMemoryStore(), kp);
        dstStore = new SecureConfigStore(new InMemoryStore(), kp);
    }

    @After
    public void tearDown() {
        srcBackend.close();
        dstBackend.close();
        deleteTree(tempDir);
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteTree(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    @Test
    public void exportsAndImportsEncryptedNavibakRoundTrip() {
        srcDb.toggleWatchlist(555L, "alpha", "priority target");
        srcDb.insertUnifiedEvent("telegram", "t1", "alpha", "Title", "Encrypted backup test", "", "hash_bak", System.currentTimeMillis());
        srcStore.setConnectionProfile(ConnectionProfile.CLOUD);
        srcStore.setCloudBridgeUrl("https://bridge.example.org");
        srcStore.setActiveRoleId("analyst");
        srcStore.setSecretSync(SecureConfigStore.KEY_BRIDGE_TOKEN, "tok-roundtrip-123");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        BackupResult exp = PortableBackupManager.exportToStream(cacheDir, srcDb, srcStore, out, "StrongPass!".toCharArray(), true);
        assertTrue(exp.message, exp.ok);
        byte[] archive = out.toByteArray();
        assertTrue(archive.length > 64);

        // Wrong password must fail without touching dstDb
        BackupResult wrongPwd = PortableBackupManager.importFromStream(
                cacheDir, dstDb, dstStore, new ByteArrayInputStream(archive), archive.length, "WrongPass!".toCharArray());
        assertFalse(wrongPwd.ok);
        assertEquals(0, dstDb.countRows("unified_events"));

        // Tampered byte must fail GCM/integrity verification
        byte[] tampered = Arrays.copyOf(archive, archive.length);
        tampered[tampered.length - 1] ^= 0x55;
        BackupResult badTag = PortableBackupManager.importFromStream(
                cacheDir, dstDb, dstStore, new ByteArrayInputStream(tampered), tampered.length, "StrongPass!".toCharArray());
        assertFalse(badTag.ok);

        // Oversized declared size rejected
        BackupResult tooBig = PortableBackupManager.importFromStream(
                cacheDir, dstDb, dstStore, new ByteArrayInputStream(archive), PortableBackupManager.MAX_BACKUP_BYTES + 1, "StrongPass!".toCharArray());
        assertFalse(tooBig.ok);

        // Valid import restores DB, Watchlist, profile, role, and token atomically
        BackupResult imp = PortableBackupManager.importFromStream(
                cacheDir, dstDb, dstStore, new ByteArrayInputStream(archive), archive.length, "StrongPass!".toCharArray());
        assertTrue(imp.message, imp.ok);
        assertEquals(1, dstDb.countRows("unified_events"));
        assertTrue(dstDb.isInWatchlist(555L));
        assertEquals(ConnectionProfile.CLOUD, dstStore.getConnectionProfile());
        assertEquals("https://bridge.example.org", dstStore.getCloudBridgeUrl());
        assertEquals("analyst", dstStore.getActiveRoleId());
        assertEquals("tok-roundtrip-123", dstStore.readSecretSync(SecureConfigStore.KEY_BRIDGE_TOKEN));

        // Temp cache dir must be clean after export/import finally blocks
        String[] leftovers = cacheDir.list();
        assertTrue(leftovers == null || leftovers.length == 0);
    }
}
