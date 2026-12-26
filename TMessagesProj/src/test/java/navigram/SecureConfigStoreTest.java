package navigram;

import org.junit.Test;

import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.AEADBadTagException;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

import navigram.security.ConnectionProfile;
import navigram.security.SecureConfigStore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SecureConfigStoreTest {

    private static final class InMemoryStore implements SecureConfigStore.KeyValueStore {
        final Map<String, Object> map = new HashMap<>();

        @Override public String getString(String key, String defValue) {
            Object v = map.get(key);
            return v instanceof String ? (String) v : defValue;
        }
        @Override public boolean getBoolean(String key, boolean defValue) {
            Object v = map.get(key);
            return v instanceof Boolean ? (Boolean) v : defValue;
        }
        @Override public void putString(String key, String value) { map.put(key, value); }
        @Override public void putBoolean(String key, boolean value) { map.put(key, value); }
        @Override public void remove(String key) { map.remove(key); }
        @Override public void clear() { map.clear(); }
    }

    private static SecretKey newAesKey() throws Exception {
        KeyGenerator kg = KeyGenerator.getInstance("AES");
        kg.init(256);
        return kg.generateKey();
    }

    @Test
    public void encryptsAndRecoversWithoutPlaintextOnKeyInvalidation() throws Exception {
        InMemoryStore mem = new InMemoryStore();
        SecretKey key1 = newAesKey();
        SecureConfigStore.KeyProvider kp1 = new SecureConfigStore.KeyProvider() {
            @Override public SecretKey getOrCreateKey() { return key1; }
            @Override public void deleteKey() {}
        };

        SecureConfigStore store = new SecureConfigStore(mem, kp1);
        assertTrue(store.setSecretSync(SecureConfigStore.KEY_BRIDGE_TOKEN, "top-secret-token"));
        String rawStored = mem.getString(SecureConfigStore.KEY_BRIDGE_TOKEN, "");
        assertTrue(rawStored.startsWith("v1:"));
        assertNotEquals("top-secret-token", rawStored);
        assertFalse(rawStored.contains("top-secret-token"));
        assertEquals("top-secret-token", store.readSecretSync(SecureConfigStore.KEY_BRIDGE_TOKEN));
        assertFalse(store.isNeedReauth());

        // Simulate Keystore rotation / AEADBadTagException on decrypt
        SecretKey key2 = newAesKey();
        SecureConfigStore storeRotated = new SecureConfigStore(mem, new SecureConfigStore.KeyProvider() {
            @Override public SecretKey getOrCreateKey() { return key2; }
            @Override public void deleteKey() {}
        });
        assertEquals("", storeRotated.readSecretSync(SecureConfigStore.KEY_BRIDGE_TOKEN));
        assertTrue(storeRotated.isNeedReauth());
        assertNull(mem.getString(SecureConfigStore.KEY_BRIDGE_TOKEN, null));

        // Simulate Keystore permanent failure on write: never writes plaintext!
        SecureConfigStore storeBroken = new SecureConfigStore(mem, new SecureConfigStore.KeyProvider() {
            @Override public SecretKey getOrCreateKey() throws GeneralSecurityException {
                throw new AEADBadTagException("Key permanently invalidated");
            }
            @Override public void deleteKey() {}
        });
        assertFalse(storeBroken.setSecretSync(SecureConfigStore.KEY_GEMINI_API_KEY, "AIzaPlaintextMustNotPersist"));
        assertNull(mem.getString(SecureConfigStore.KEY_GEMINI_API_KEY, null));
        assertTrue(storeBroken.isNeedReauth());
    }

    @Test
    public void validatesConnectionProfiles() {
        assertTrue(ConnectionProfile.validateProfileUrl(ConnectionProfile.LOCAL, "http://127.0.0.1:8090").valid);
        assertFalse(ConnectionProfile.validateProfileUrl(ConnectionProfile.LOCAL, "http://example.org:8090").valid);

        ConnectionProfile.ValidationResult lanHttp = ConnectionProfile.validateProfileUrl(ConnectionProfile.LAN, "http://192.0.2.10:8090");
        assertTrue(lanHttp.valid);
        assertTrue(lanHttp.lanCleartextWarning);

        assertFalse(ConnectionProfile.validateProfileUrl(ConnectionProfile.CLOUD, "http://bridge.example.org").valid);
        assertTrue(ConnectionProfile.validateProfileUrl(ConnectionProfile.CLOUD, "https://bridge.example.org").valid);
    }
}
