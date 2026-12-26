package navigram;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

import navigram.storage.NaviDatabase;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class NaviDatabaseTest {

    private File tempDir;
    private PythonSqliteTestBackend backend;
    private NaviDatabase db;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("navidb_test_").toFile();
        backend = new PythonSqliteTestBackend(new File(tempDir, "navi_engine.db"));
        db = new NaviDatabase(backend);
    }

    @After
    public void tearDown() {
        backend.close();
        File[] files = tempDir.listFiles();
        if (files != null) {
            for (File f : files) //noinspection ResultOfMethodCallIgnored
                f.delete();
        }
        //noinspection ResultOfMethodCallIgnored
        tempDir.delete();
    }

    @Test
    public void safeFtsQueryEscapesOperatorsAndPunctuation() {
        assertEquals("\"alpha\"* \"beta\"*", NaviDatabase.safeFtsQuery("alpha AND \"beta\"* (OR) NOT NEAR!"));
        assertEquals("", NaviDatabase.safeFtsQuery("   !!! --- AND OR   "));
        assertEquals("\"привіт\"* \"світ\"*", NaviDatabase.safeFtsQuery("привіт світ"));
    }

    @Test
    public void unifiedEventsDedupFts5TriggersAnd30DayRetentionWork() {
        assertTrue(db.isFts5Available());
        long now = System.currentTimeMillis();
        long old = now - (35L * 24L * 60L * 60L * 1000L);

        assertTrue(db.insertUnifiedEvent("telegram", "e1", "alice", "Watchlist Hit", "alpha beacon detected", "", "hash1", now));
        assertFalse(db.insertUnifiedEvent("telegram", "e1", "alice", "Watchlist Hit", "alpha beacon detected", "", "hash1", now));
        assertTrue(db.insertUnifiedEvent("youtube", "e2", "bob", "Old Clip", "stale archive item", "https://youtu.be/1", "hash2", old));

        List<NaviDatabase.UnifiedEventRecord> hits = db.queryUnifiedEvents("telegram", "beacon", 10);
        assertEquals(1, hits.size());
        assertEquals("e1", hits.get(0).externalId);

        // Update trigger (au) updates FTS5 index
        assertTrue(db.updateUnifiedEventText(hits.get(0).id, "Updated Title", "cobalt signal updated"));
        assertEquals(0, db.queryUnifiedEvents("all", "beacon", 10).size());
        assertEquals(1, db.queryUnifiedEvents("all", "cobalt", 10).size());

        // Delete trigger + 30-day retention cleanup
        db.runRetentionCleanup(now);
        assertEquals(1, db.countRows("unified_events"));
        assertEquals(0, db.queryUnifiedEvents("youtube", "stale", 10).size());
    }

    @Test
    public void pendingSyncDedupsAndCapsAt1000Rows() {
        assertTrue(db.enqueuePendingSync("/core/remember", "{\"content\":\"same\"}", 100L));
        assertFalse(db.enqueuePendingSync("/core/remember", "{\"content\":\"same\"}", 101L));

        for (int i = 0; i < 1015; i++) {
            db.enqueuePendingSync("/core/remember", "{\"idx\":" + i + "}", 200L + i);
        }
        assertEquals(NaviDatabase.PENDING_SYNC_LIMIT, db.countRows("pending_sync"));
    }

    @Test
    public void messageEditHistoryKeepsMax10VersionsAndClampsLength() {
        StringBuilder huge = new StringBuilder();
        for (int i = 0; i < 5000; i++) huge.append('x');
        db.recordMessageEdit(100L, 1, huge.toString(), 1000L);
        assertEquals(NaviDatabase.EDIT_HISTORY_MAX_CHARS, db.getMessageEditHistory(100L, 1).get(0).text.length());

        for (int v = 1; v <= 14; v++) {
            db.recordMessageEdit(200L, 9, "version-" + v, 2000L + v);
        }
        List<NaviDatabase.EditVersionRecord> hist = db.getMessageEditHistory(200L, 9);
        assertEquals(NaviDatabase.EDIT_HISTORY_MAX_VERSIONS, hist.size());
        assertEquals(14, hist.get(0).version);
        assertEquals(5, hist.get(hist.size() - 1).version);
    }

    @Test
    public void preservesLegacyTables() {
        db.insertProfileHistory(42L, "username", "oldnick", "newnick");
        db.insertDeletedLog(-100L, 7, 42L, "deleted secret", "");
        assertTrue(db.toggleWatchlist(42L, "newnick", "vip"));
        db.putOsintCache("Target", "{\"ok\":true}");

        assertEquals(1, db.countRows("profile_history"));
        assertEquals(1, db.countRows("deleted_log"));
        assertEquals(1, db.countRows("watchlist"));
        assertEquals(1, db.countRows("osint_cache"));
        assertTrue(db.isInWatchlist(42L));
    }
}
