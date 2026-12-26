package navigram.connectors;

import android.content.Context;

import navigram.storage.NaviDatabase;
import navigram.storage.NaviExecutors;

/**
 * Adapter capturing Watchlist events, deleted/TTL messages, edit history (max 10 versions),
 * and completed Telegram Premium voice transcriptions.
 */
public final class TelegramAdapter implements EventSourceAdapter {

    private final Context appContext;

    public TelegramAdapter(Context context) {
        this.appContext = context.getApplicationContext();
    }

    @Override
    public String getSourceId() {
        return "telegram";
    }

    @Override
    public void emit(EventEnvelope envelope) {
        ConnectorBus.publishAsync(appContext, envelope);
    }

    public void onWatchlistMessage(long dialogId, int msgId, long senderId, String author, String text, long timestampMs) {
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        String extId = "tg:" + dialogId + ":" + msgId + ":watch";
        emit(new EventEnvelope(
                "telegram",
                extId,
                author != null && !author.isEmpty() ? author : String.valueOf(senderId),
                "Watchlist",
                text.trim(),
                "",
                timestampMs > 0 ? timestampMs : System.currentTimeMillis(),
                null
        ));
    }

    public void onProfileChanged(long userId, String field, String oldValue, String newValue) {
        if (oldValue != null && oldValue.equals(newValue)) {
            return;
        }
        long now = System.currentTimeMillis();
        NaviExecutors.DB_EXECUTOR.execute(() ->
                NaviDatabase.getInstance(appContext).insertProfileHistory(userId, field, oldValue, newValue));
        String extId = "tg:profile:" + userId + ":" + field + ":" + newValue;
        emit(new EventEnvelope(
                "telegram",
                extId,
                String.valueOf(userId),
                "Profile Change (" + field + ")",
                oldValue + " → " + newValue,
                "",
                now,
                null
        ));
    }

    public void onDeletedOrTtlMessage(long chatId, int msgId, long senderId, String text, String mediaPath) {
        long now = System.currentTimeMillis();
        NaviExecutors.DB_EXECUTOR.execute(() ->
                NaviDatabase.getInstance(appContext).insertDeletedLog(chatId, msgId, senderId, text, mediaPath));
        String body = (text != null && !text.trim().isEmpty()) ? text.trim() : ("[media] " + (mediaPath == null ? "" : mediaPath));
        String extId = "tg:del:" + chatId + ":" + msgId;
        emit(new EventEnvelope(
                "telegram",
                extId,
                String.valueOf(senderId),
                "Deleted / TTL",
                body,
                "",
                now,
                null
        ));
    }

    public void onMessageEdited(long dialogId, int msgId, long senderId, String oldText, String newText, long editedAtMs) {
        long ts = editedAtMs > 0 ? editedAtMs : System.currentTimeMillis();
        NaviExecutors.DB_EXECUTOR.execute(() -> {
            NaviDatabase db = NaviDatabase.getInstance(appContext);
            if (oldText != null && !oldText.isEmpty()) {
                db.recordMessageEdit(dialogId, msgId, oldText, ts - 1);
            }
            if (newText != null && !newText.isEmpty()) {
                db.recordMessageEdit(dialogId, msgId, newText, ts);
            }
        });
        if (newText != null && !newText.trim().isEmpty()) {
            String summary = (oldText != null && !oldText.isEmpty() && !oldText.equals(newText))
                    ? (oldText + "\n→\n" + newText)
                    : newText;
            String extId = "tg:edit:" + dialogId + ":" + msgId + ":" + NaviDatabase.sha256Hex(newText).substring(0, 12);
            emit(new EventEnvelope(
                    "telegram",
                    extId,
                    String.valueOf(senderId),
                    "Message Edited",
                    summary,
                    "",
                    ts,
                    null
            ));
        }
    }

    public void onVoiceTranscribed(long dialogId, int msgId, String transcriptText) {
        if (transcriptText == null || transcriptText.trim().isEmpty()) {
            return;
        }
        String extId = "tg:voice:" + dialogId + ":" + msgId;
        emit(new EventEnvelope(
                "telegram",
                extId,
                String.valueOf(dialogId),
                "Voice Transcript (Premium)",
                transcriptText.trim(),
                "",
                System.currentTimeMillis(),
                null
        ));
    }
}
