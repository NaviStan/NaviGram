package navigram.connectors;

import android.content.Context;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import navigram.bridge.NaviAgentClient;
import navigram.storage.NaviDatabase;
import navigram.storage.NaviExecutors;

/**
 * Deduplicates incoming {@link EventEnvelope} records via SHA-256 BEFORE writing to SQLite,
 * then forwards to {@code /connectors/ingest} (or {@code pending_sync} on offline failure).
 */
public final class ConnectorBus {

    private static final int RECENT_HASH_CAP = 512;
    private static final Set<String> RECENT_HASHES = Collections.synchronizedSet(
            Collections.newSetFromMap(new LinkedHashMap<String, Boolean>(RECENT_HASH_CAP, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > RECENT_HASH_CAP;
                }
            })
    );

    private ConnectorBus() {
    }

    public static void publishAsync(Context context, EventEnvelope envelope) {
        if (context == null || envelope == null) {
            return;
        }
        if (RECENT_HASHES.contains(envelope.contentHash)) {
            return;
        }
        Context appCtx = context.getApplicationContext();
        NaviExecutors.DB_EXECUTOR.execute(() -> {
            try {
                NaviDatabase db = NaviDatabase.getInstance(appCtx);
                if (db.hasUnifiedEventHash(envelope.contentHash)) {
                    RECENT_HASHES.add(envelope.contentHash);
                    return;
                }
                boolean inserted = db.insertUnifiedEvent(
                        envelope.source,
                        envelope.externalId,
                        envelope.author,
                        envelope.title,
                        envelope.text,
                        envelope.url,
                        envelope.contentHash,
                        envelope.timestamp
                );
                RECENT_HASHES.add(envelope.contentHash);
                if (inserted) {
                    NaviAgentClient.getInstance(appCtx).ingestConnectorEvent(
                            envelope.toJsonObject(),
                            "connector_bus",
                            null
                    );
                }
            } catch (Throwable ignored) {
            }
        });
    }

    public static void clearRecentCache() {
        RECENT_HASHES.clear();
    }
}
