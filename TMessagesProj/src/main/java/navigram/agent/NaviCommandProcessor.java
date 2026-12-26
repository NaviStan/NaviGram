package navigram.agent;

import android.content.Context;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import navigram.bridge.NaviAgentClient;
import navigram.bridge.NaviCardModels.NaviAction;
import navigram.bridge.NaviCardModels.NaviBridgeResponse;
import navigram.bridge.NaviCardModels.NaviCard;
import navigram.security.SecureConfigStore;
import navigram.storage.NaviDatabase;
import navigram.storage.NaviExecutors;

/**
 * Unified command processor for /status, /find, /remember, /backup, /events, and /sync.
 * Runs local SQLite FTS5 actions offline off the main thread, and delegates to the Bridge when relevant.
 */
public final class NaviCommandProcessor {

    public interface Callback {
        void onResult(NaviBridgeResponse response);
    }

    private NaviCommandProcessor() {
    }

    public static void execute(Context context, String rawInput, String screenTag, Callback cb) {
        if (context == null || cb == null) return;
        String input = rawInput == null ? "" : rawInput.trim();
        if (input.isEmpty()) {
            cb.onResult(NaviBridgeResponse.error("Empty command", 0));
            return;
        }
        Context appCtx = context.getApplicationContext();
        String lower = input.toLowerCase(Locale.US);

        if (lower.equals("/status")) {
            NaviExecutors.DB_EXECUTOR.execute(() -> {
                NaviDatabase db = NaviDatabase.getInstance(appCtx);
                SecureConfigStore store = SecureConfigStore.getInstance(appCtx);
                String summary = "Profile: " + store.getConnectionProfile().getId().toUpperCase(Locale.US)
                        + "\nEvents: " + db.countRows("unified_events")
                        + " | Pending sync: " + db.countRows("pending_sync")
                        + " | Watchlist: " + db.countRows("watchlist")
                        + " | Deleted: " + db.countRows("deleted_log")
                        + " | Edits: " + db.countRows("message_edit_history");
                NaviCard card = new NaviCard(
                        "NAVI Local Status",
                        summary,
                        Arrays.asList(
                                store.getConnectionProfile().getId().toUpperCase(Locale.US),
                                db.isFts5Available() ? "FTS5" : "LIKE"
                        ),
                        Arrays.asList(
                                new NaviAction("Sync", "command", "/sync"),
                                new NaviAction("Events", "command", "/events"),
                                new NaviAction("Copy", "copy", summary)
                        )
                );
                NaviExecutors.postToMain(() -> cb.onResult(new NaviBridgeResponse(true, "1", card, "{}", summary, "", 200)));
            });
            return;
        }

        if (lower.startsWith("/find ")) {
            String query = input.substring(6).trim();
            NaviExecutors.DB_EXECUTOR.execute(() -> {
                NaviDatabase db = NaviDatabase.getInstance(appCtx);
                List<NaviDatabase.UnifiedEventRecord> hits = db.queryUnifiedEvents("all", query, 10);
                StringBuilder sb = new StringBuilder();
                if (hits.isEmpty()) {
                    sb.append("No local FTS5 matches for: ").append(query);
                } else {
                    for (NaviDatabase.UnifiedEventRecord ev : hits) {
                        sb.append("[").append(ev.source.toUpperCase(Locale.US)).append("] ");
                        if (!ev.title.isEmpty()) sb.append(ev.title).append(" — ");
                        sb.append(trim(ev.text, 120)).append("\n");
                    }
                }
                String out = sb.toString().trim();
                NaviCard card = new NaviCard(
                        "Local FTS5: " + query,
                        out,
                        Collections.singletonList("OFFLINE FTS5 (" + hits.size() + ")"),
                        Collections.singletonList(new NaviAction("Copy", "copy", out))
                );
                NaviExecutors.postToMain(() -> cb.onResult(new NaviBridgeResponse(true, "1", card, "{}", out, "", 200)));
            });
            return;
        }

        if (lower.startsWith("/remember ")) {
            String content = input.substring(10).trim();
            NaviAgentClient.getInstance(appCtx).remember(content, "hub_cmd", screenTag, res -> {
                if (res.ok) {
                    cb.onResult(res);
                } else {
                    NaviCard card = new NaviCard(
                            "Queued Offline",
                            "Saved to pending_sync for later delivery:\n" + trim(content, 200),
                            Collections.singletonList("PENDING_SYNC"),
                            Collections.singletonList(new NaviAction("Sync Now", "command", "/sync"))
                    );
                    cb.onResult(new NaviBridgeResponse(true, "1", card, "{}", card.summary, "", 202));
                }
            });
            return;
        }

        if (lower.equals("/backup")) {
            NaviAgentClient.getInstance(appCtx).triggerBackup(screenTag, cb::onResult);
            return;
        }

        if (lower.equals("/events")) {
            NaviExecutors.DB_EXECUTOR.execute(() -> {
                NaviDatabase db = NaviDatabase.getInstance(appCtx);
                List<NaviDatabase.UnifiedEventRecord> events = db.queryUnifiedEvents("all", "", 10);
                StringBuilder sb = new StringBuilder();
                if (events.isEmpty()) {
                    sb.append("No unified events stored.");
                } else {
                    for (NaviDatabase.UnifiedEventRecord ev : events) {
                        sb.append("• [").append(ev.source).append("] ").append(trim(ev.text, 100)).append("\n");
                    }
                }
                String out = sb.toString().trim();
                NaviCard card = new NaviCard(
                        "Recent Events (" + events.size() + ")",
                        out,
                        Collections.singletonList("LOCAL"),
                        Collections.singletonList(new NaviAction("Copy", "copy", out))
                );
                NaviExecutors.postToMain(() -> cb.onResult(new NaviBridgeResponse(true, "1", card, "{}", out, "", 200)));
            });
            return;
        }

        if (lower.equals("/sync")) {
            NaviExecutors.IO_EXECUTOR.execute(() -> {
                int delivered = navigram.bridge.NaviSyncManager.flushPendingSync(appCtx);
                int left = NaviDatabase.getInstance(appCtx).countRows("pending_sync");
                String msg = "Delivered: " + delivered + " | Remaining in pending_sync: " + left;
                NaviCard card = new NaviCard(
                        "Queue Sync",
                        msg,
                        Collections.singletonList(left == 0 ? "CLEAN" : "QUEUED"),
                        Collections.singletonList(new NaviAction("Status", "command", "/status"))
                );
                NaviExecutors.postToMain(() -> cb.onResult(new NaviBridgeResponse(true, "1", card, "{}", msg, "", 200)));
            });
            return;
        }

        if (lower.startsWith("/")) {
            NaviAgentClient.getInstance(appCtx).sendCommand(input, screenTag, cb::onResult);
        } else {
            NaviRole role = NaviRole.fromId(SecureConfigStore.getInstance(appCtx).getActiveRoleId());
            NaviAgentClient.getInstance(appCtx).chat(input, role.systemPrompt, true, screenTag, cb::onResult);
        }
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        String one = s.replace('\n', ' ').trim();
        return one.length() <= max ? one : one.substring(0, max) + "…";
    }
}
