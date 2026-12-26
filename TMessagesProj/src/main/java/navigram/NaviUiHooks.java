package navigram;

import android.app.AlertDialog;
import android.content.Context;
import android.net.Uri;
import android.view.View;
import android.widget.EditText;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.tgnet.NativeByteBuffer;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.NaviEngine.NaviConfig;
import org.telegram.ui.NaviEngine.NaviMetadataStripper;
import org.telegram.ui.NaviEngine.NaviSettingsActivity;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import navigram.agent.NaviRole;
import navigram.bridge.NaviAgentClient;
import navigram.bridge.NaviSyncManager;
import navigram.connectors.TelegramAdapter;
import navigram.security.SecureConfigStore;
import navigram.storage.NaviDatabase;
import navigram.storage.NaviExecutors;
import navigram.ui.hub.NaviCardRenderer;
import navigram.ui.hub.NaviCommandBarOverlay;
import navigram.ui.hub.NaviHubFragment;

/**
 * Single minimal entry point for all Telegram / Nagram core hooks in NaviGram v6.0.
 */
public final class NaviUiHooks {

    private static final AtomicBoolean RETENTION_DONE = new AtomicBoolean(false);
    private static volatile WeakReference<EditText> activeDraftTarget = new WeakReference<>(null);

    private NaviUiHooks() {
    }

    public static void onAppForeground(Context context) {
        if (context == null) return;
        Context appCtx = context.getApplicationContext();
        NaviExecutors.IO_EXECUTOR.execute(() -> {
            try {
                SecureConfigStore.getInstance(appCtx).warmUp();
                if (RETENTION_DONE.compareAndSet(false, true)) {
                    NaviDatabase.getInstance(appCtx).runRetentionCleanup(System.currentTimeMillis());
                }
                NaviSyncManager.onAppStartOrResume(appCtx);
            } catch (Throwable ignored) {
            }
        });
    }

    public static void openHub(BaseFragment host) {
        try {
            if (host != null) {
                host.presentFragment(new NaviHubFragment());
            }
        } catch (Throwable ignored) {
        }
    }

    public static void openControlCenter(BaseFragment host) {
        try {
            if (host != null) {
                host.presentFragment(new NaviSettingsActivity());
            }
        } catch (Throwable ignored) {
        }
    }

    public static void registerDraftTarget(EditText editText) {
        activeDraftTarget = new WeakReference<>(editText);
    }

    public static void insertDraftOrCopy(Context ctx, String draftText) {
        if (draftText == null || draftText.trim().isEmpty()) return;
        EditText et = activeDraftTarget.get();
        if (et != null) {
            NaviExecutors.postToMain(() -> {
                try {
                    et.setText(draftText.trim());
                    et.setSelection(draftText.trim().length());
                    et.requestFocus();
                    Toast.makeText(ctx, R.string.NaviDraftInserted, Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {
                    AndroidUtilities.addToClipboard(draftText.trim());
                    Toast.makeText(ctx, R.string.NaviCopied, Toast.LENGTH_SHORT).show();
                }
            });
        } else {
            AndroidUtilities.addToClipboard(draftText.trim());
            Toast.makeText(ctx, R.string.NaviCopied, Toast.LENGTH_SHORT).show();
        }
    }

    public static void attachFloatingAgentBar(BaseFragment host, View rootView, boolean aboveBottomBar) {
        try {
            NaviCommandBarOverlay.attach(host, rootView, aboveBottomBar);
        } catch (Throwable ignored) {
        }
    }

    public static void updateFloatingAgentBarVisibility(View rootView) {
        try {
            NaviCommandBarOverlay.updateVisibility(rootView);
        } catch (Throwable ignored) {
        }
    }

    public static void onChatDestroyed() {
        try {
            Context ctx = ApplicationLoader.applicationContext;
            if (ctx != null) {
                NaviAgentClient.getInstance(ctx).cancelScreenCalls("chat");
            }
        } catch (Throwable ignored) {
        }
    }

    public static void askAgentForMessages(BaseFragment host, List<MessageObject> messages) {
        if (host == null) return;
        Context ctx = host.getParentActivity() != null ? host.getParentActivity() : host.getContext();
        if (ctx == null) return;
        String text = extractCombinedText(messages);
        if (text.isEmpty()) return;
        NaviRole role = NaviRole.fromId(SecureConfigStore.getInstance(ctx).getActiveRoleId());
        NaviAgentClient.getInstance(ctx).chat(text, role.systemPrompt, true, "chat", res -> {
            if (res.card != null) {
                View view = NaviCardRenderer.renderCard(
                        ctx,
                        res.card,
                        NaviConfig.getCardColor(),
                        NaviConfig.getAccentColor(),
                        NaviConfig.getTextColor(),
                        NaviConfig.getSubTextColor(),
                        new NaviCardRenderer.ActionHandler() {
                            @Override
                            public void onCommand(String command) {
                                navigram.agent.NaviCommandProcessor.execute(ctx, command, "chat", r2 ->
                                        Toast.makeText(ctx, r2.textReply.isEmpty() ? r2.errorMessage : r2.textReply, Toast.LENGTH_LONG).show());
                            }

                            @Override
                            public void onDraft(String draftText) {
                                insertDraftOrCopy(ctx, draftText);
                            }
                        }
                );
                new AlertDialog.Builder(ctx).setView(view).setNegativeButton(R.string.NaviClose, null).show();
            } else {
                String msg = res.ok ? res.textReply : res.errorMessage;
                new AlertDialog.Builder(ctx)
                        .setTitle(R.string.NaviHubTitle)
                        .setMessage(msg)
                        .setPositiveButton(R.string.NaviClose, null)
                        .show();
            }
        });
    }

    public static void draftReplyForMessages(BaseFragment host, EditText inputField, List<MessageObject> messages) {
        if (host == null) return;
        Context ctx = host.getParentActivity() != null ? host.getParentActivity() : host.getContext();
        if (ctx == null) return;
        if (inputField != null) {
            registerDraftTarget(inputField);
        }
        String text = extractCombinedText(messages);
        if (text.isEmpty()) return;
        String prompt = "Write ONLY a concise reply message draft (no quotes, no auto-send) for:\n" + text;
        NaviRole role = NaviRole.fromId(SecureConfigStore.getInstance(ctx).getActiveRoleId());
        NaviAgentClient.getInstance(ctx).chat(prompt, role.systemPrompt, true, "chat", res -> {
            if (res.ok && !res.textReply.isEmpty()) {
                insertDraftOrCopy(ctx, res.textReply);
            } else {
                Toast.makeText(ctx, res.errorMessage.isEmpty() ? "Error" : res.errorMessage, Toast.LENGTH_SHORT).show();
            }
        });
    }

    public static void rememberMessages(Context ctx, List<MessageObject> messages) {
        if (ctx == null) return;
        String text = extractCombinedText(messages);
        if (text.isEmpty()) return;
        NaviAgentClient.getInstance(ctx).remember(text, "telegram", "chat", res ->
                Toast.makeText(ctx, res.ok ? "OK" : ctx.getString(R.string.NaviRememberQueued), Toast.LENGTH_SHORT).show());
    }

    public static void toggleWatchlistForMessage(Context ctx, MessageObject msg) {
        if (ctx == null || msg == null) return;
        long senderId = msg.getSenderId();
        NaviExecutors.DB_EXECUTOR.execute(() -> {
            boolean active = NaviDatabase.getInstance(ctx).toggleWatchlist(senderId, "", "from chat menu");
            NaviExecutors.postToMain(() -> Toast.makeText(
                    ctx,
                    active ? R.string.NaviWatchlistToggledOn : R.string.NaviWatchlistToggledOff,
                    Toast.LENGTH_SHORT
            ).show());
        });
    }

    public static void onMessageDeleted(long chatId, int msgId, TLRPC.Message message) {
        if (message == null || ApplicationLoader.applicationContext == null) return;
        long senderId = extractSenderId(message);
        String text = message.message != null ? message.message : "";
        String mediaPath = message.attachPath != null ? message.attachPath : "";
        if (!text.isEmpty() || !mediaPath.isEmpty()) {
            new TelegramAdapter(ApplicationLoader.applicationContext)
                    .onDeletedOrTtlMessage(chatId, msgId, senderId, text, mediaPath);
        }
    }

    public static void onUserSnapshot(TLRPC.User oldUser, TLRPC.User newUser) {
        if (oldUser == null || newUser == null || oldUser.id != newUser.id || ApplicationLoader.applicationContext == null) {
            return;
        }
        if (!NaviConfig.isWatchlistEnabled()) return;
        TelegramAdapter adapter = new TelegramAdapter(ApplicationLoader.applicationContext);
        String oldU = org.telegram.messenger.UserObject.getPublicUsername(oldUser);
        String newU = org.telegram.messenger.UserObject.getPublicUsername(newUser);
        if (oldU != null && newU != null && !oldU.equals(newU)) {
            adapter.onProfileChanged(newUser.id, "username", oldU, newU);
        }
        String oldName = ((oldUser.first_name != null ? oldUser.first_name : "") + " " + (oldUser.last_name != null ? oldUser.last_name : "")).trim();
        String newName = ((newUser.first_name != null ? newUser.first_name : "") + " " + (newUser.last_name != null ? newUser.last_name : "")).trim();
        if (!oldName.isEmpty() && !newName.isEmpty() && !oldName.equals(newName)) {
            adapter.onProfileChanged(newUser.id, "name", oldName, newName);
        }
    }

    public static void onMessagesUpdated(long dialogId, ArrayList<MessageObject> messages, boolean scheduled) {
        if (scheduled || messages == null || messages.isEmpty() || ApplicationLoader.applicationContext == null) {
            return;
        }
        if (!NaviConfig.isWatchlistEnabled()) return;
        Context appCtx = ApplicationLoader.applicationContext;
        NaviExecutors.DB_EXECUTOR.execute(() -> {
            NaviDatabase db = NaviDatabase.getInstance(appCtx);
            TelegramAdapter adapter = new TelegramAdapter(appCtx);
            for (MessageObject mo : messages) {
                if (mo == null || mo.messageOwner == null) continue;
                long sender = mo.getSenderId();
                if (db.isInWatchlist(sender) || db.isInWatchlist(dialogId)) {
                    String txt = extractSingleMessageText(mo);
                    if (!txt.isEmpty()) {
                        adapter.onWatchlistMessage(dialogId, mo.getId(), sender, String.valueOf(sender), txt, mo.messageOwner.date * 1000L);
                    }
                }
            }
        });
    }

    public static void onMessageEditedFromStorage(long dialogId, TLRPC.Message newMessage, NativeByteBuffer oldBuffer) {
        if (newMessage == null || ApplicationLoader.applicationContext == null) return;
        String oldText = "";
        try {
            if (oldBuffer != null) {
                int pos = oldBuffer.position();
                int constructor = oldBuffer.readInt32(false);
                TLRPC.Message oldMsg = TLRPC.Message.TLdeserialize(oldBuffer, constructor, false);
                if (oldMsg != null && oldMsg.message != null) {
                    oldText = oldMsg.message;
                }
                oldBuffer.position(pos);
            }
        } catch (Throwable ignored) {
        }
        String newText = newMessage.message != null ? newMessage.message : "";
        if (oldText.equals(newText)) {
            return;
        }
        new TelegramAdapter(ApplicationLoader.applicationContext)
                .onMessageEdited(dialogId, newMessage.id, extractSenderId(newMessage), oldText, newText, System.currentTimeMillis());
    }

    public static void onVoiceTranscribed(long dialogId, int msgId, String text, boolean isFinal) {
        if (!isFinal || text == null || text.trim().isEmpty() || ApplicationLoader.applicationContext == null) {
            return;
        }
        new TelegramAdapter(ApplicationLoader.applicationContext).onVoiceTranscribed(dialogId, msgId, text);
    }

    public static String stripExifIfNeeded(Context context, String filePath, Uri uri) {
        try {
            if (!NaviConfig.isStripExif()) {
                return filePath;
            }
            return NaviMetadataStripper.stripMetadata(context, filePath, uri);
        } catch (Throwable t) {
            return filePath;
        }
    }

    private static long extractSenderId(TLRPC.Message message) {
        if (message == null || message.from_id == null) return 0L;
        if (message.from_id.user_id != 0) return message.from_id.user_id;
        if (message.from_id.chat_id != 0) return -message.from_id.chat_id;
        if (message.from_id.channel_id != 0) return -message.from_id.channel_id;
        return 0L;
    }

    public static String extractSingleMessageText(MessageObject mo) {
        if (mo == null) return "";
        if (mo.messageOwner != null && mo.messageOwner.voiceTranscriptionFinal
                && mo.messageOwner.voiceTranscription != null && !mo.messageOwner.voiceTranscription.trim().isEmpty()) {
            return mo.messageOwner.voiceTranscription.trim();
        }
        if (mo.messageOwner != null && mo.messageOwner.message != null && !mo.messageOwner.message.trim().isEmpty()) {
            return mo.messageOwner.message.trim();
        }
        if (mo.messageText != null && mo.messageText.length() > 0) {
            return mo.messageText.toString().trim();
        }
        if (mo.isDocument() && mo.getDocumentName() != null) {
            return "[file] " + mo.getDocumentName();
        }
        return "";
    }

    private static String extractCombinedText(List<MessageObject> messages) {
        if (messages == null || messages.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int cap = Math.min(messages.size(), 50);
        for (int i = 0; i < cap; i++) {
            String t = extractSingleMessageText(messages.get(i));
            if (!t.isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(t);
            }
        }
        return sb.toString();
    }
}
