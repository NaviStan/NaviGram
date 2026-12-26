package navigram.connectors;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import navigram.security.SecureConfigStore;
import navigram.storage.NaviDatabase;
import navigram.storage.NaviExecutors;

/**
 * NotificationListenerService adapter (DISABLED by default).
 * Delegates filtering to pure {@link NotificationFilter} and deduplicates via SHA-256 BEFORE DB write.
 */
public final class NotificationBridgeService extends NotificationListenerService {

    private static final int HASH_CACHE_SIZE = 512;
    private static final Set<String> RECENT_HASHES = Collections.synchronizedSet(
            Collections.newSetFromMap(new LinkedHashMap<String, Boolean>(HASH_CACHE_SIZE, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > HASH_CACHE_SIZE;
                }
            })
    );

    public static NotificationFilter.FilterDecision evaluateNotification(
            boolean serviceEnabled,
            String ownPackage,
            Set<String> allowlist,
            String pkg,
            int flags,
            String title,
            String text,
            long postTimeMs,
            Set<String> recentHashes,
            Predicate<String> dbHashExists
    ) {
        return NotificationFilter.evaluateNotification(
                serviceEnabled, ownPackage, allowlist, pkg, flags, title, text, postTimeMs, recentHashes, dbHashExists);
    }

    public static String mapPackageToSource(String pkg) {
        return NotificationFilter.mapPackageToSource(pkg);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) {
            return;
        }
        SecureConfigStore store = SecureConfigStore.getInstance(this);
        if (!store.isNotificationBridgeEnabled()) {
            return;
        }

        Notification n = sbn.getNotification();
        int flags = n.flags;
        String pkg = sbn.getPackageName();
        String ownPkg = getPackageName();
        Set<String> allowlist = store.getNotificationAllowlist();

        if (pkg == null || pkg.equals(ownPkg) || !allowlist.contains(pkg)) {
            return;
        }
        if ((flags & Notification.FLAG_ONGOING_EVENT) != 0 || (flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
            return;
        }

        Bundle extras = n.extras;
        String title = "";
        String text = "";
        if (extras != null) {
            CharSequence t = extras.getCharSequence(Notification.EXTRA_TITLE);
            CharSequence tx = extras.getCharSequence(Notification.EXTRA_TEXT);
            if (t != null) title = t.toString();
            if (tx != null) text = tx.toString();
        }
        final String finalTitle = title;
        final String finalText = text;
        final long postTime = sbn.getPostTime();

        NaviExecutors.DB_EXECUTOR.execute(() -> {
            NaviDatabase db = NaviDatabase.getInstance(getApplicationContext());
            NotificationFilter.FilterDecision decision = NotificationFilter.evaluateNotification(
                    store.isNotificationBridgeEnabled(),
                    ownPkg,
                    allowlist,
                    pkg,
                    flags,
                    finalTitle,
                    finalText,
                    postTime,
                    RECENT_HASHES,
                    db::hasUnifiedEventHash
            );
            if (decision.accepted && decision.envelope != null) {
                ConnectorBus.publishAsync(getApplicationContext(), decision.envelope);
            }
        });
    }

    public static void clearRecentCache() {
        RECENT_HASHES.clear();
    }
}
