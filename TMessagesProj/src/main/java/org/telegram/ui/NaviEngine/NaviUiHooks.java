package org.telegram.ui.NaviEngine;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.SettingsActivity;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import tw.nekomimi.nekogram.settings.NekoGhostModeActivity;

public final class NaviUiHooks {

    private static final String BOTTOM_BAR_TAG = "navi_nicegram_bottom_bar";

    private NaviUiHooks() {
    }

    public static void openControlCenter(BaseFragment host) {
        try {
            if (host != null) {
                host.presentFragment(new NaviSettingsActivity());
            }
        } catch (Throwable ignored) {
        }
    }

    public static void openOsintSheet(BaseFragment host, TLRPC.User user) {
        try {
            if (host == null) return;
            Context ctx = host.getParentActivity() != null ? host.getParentActivity() : host.getContext();
            if (ctx == null) return;
            NaviOsintSheet sheet = new NaviOsintSheet(ctx, user);
            host.showDialog(sheet);
        } catch (Throwable ignored) {
        }
    }

    public static void openChatScanner(BaseFragment host, List<MessageObject> messages) {
        try {
            if (host == null) return;
            Context ctx = host.getParentActivity() != null ? host.getParentActivity() : host.getContext();
            if (ctx == null) return;
            List<String> texts = extractMessageTexts(messages, 300, false);
            NaviChatScanner sheet = new NaviChatScanner(ctx, texts);
            host.showDialog(sheet);
        } catch (Throwable ignored) {
        }
    }

    public static void exportChatToLlm(BaseFragment host, String chatTitle, List<MessageObject> messages) {
        try {
            if (host == null) return;
            Context ctx = host.getParentActivity() != null ? host.getParentActivity() : host.getContext();
            if (ctx == null) return;
            String dump = buildChatDump(chatTitle, messages, 80);
            AndroidUtilities.addToClipboard(dump);
            Toast.makeText(ctx, "Контекст чата для LLM скопирован в буфер обмена", Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    public static void analyzeChatWithAi(BaseFragment host, String chatTitle, List<MessageObject> messages) {
        try {
            if (host == null) return;
            Context ctx = host.getParentActivity() != null ? host.getParentActivity() : host.getContext();
            if (ctx == null) return;
            String dump = buildChatDump(chatTitle, messages, 60);
            if (dump.trim().isEmpty()) {
                Toast.makeText(ctx, "В чате нет текстовых сообщений для анализа", Toast.LENGTH_SHORT).show();
                return;
            }
            Toast.makeText(ctx, "NaviEngine ИИ анализирует чат...", Toast.LENGTH_SHORT).show();
            NaviAiClient.analyzeChat(dump, new NaviAiClient.Callback() {
                @Override
                public void onSuccess(String text) {
                    showCopyableDialog(ctx, "Анализ чата (ИИ)", text);
                }

                @Override
                public void onError(String message) {
                    showCopyableDialog(ctx, "Ошибка ИИ-анализа", message);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    public static void openDraftReplyDialog(Context ctx, BaseFragment parentFragment, EditText targetEditText) {
        try {
            if (ctx == null || targetEditText == null) return;
            List<MessageObject> msgs = null;
            String chatTitle = "Chat";
            if (parentFragment instanceof ChatActivity) {
                ChatActivity ca = (ChatActivity) parentFragment;
                msgs = ca.messages;
                if (ca.getCurrentChat() != null && ca.getCurrentChat().title != null) {
                    chatTitle = ca.getCurrentChat().title;
                } else if (ca.getCurrentUser() != null) {
                    chatTitle = UserObject.getUserName(ca.getCurrentUser());
                }
            }
            final String contextDump = buildChatDump(chatTitle, msgs, 15);
            final String currentDraft = targetEditText.getText() != null ? targetEditText.getText().toString().trim() : "";

            final String[] labels = new String[]{
                    "Коротко",
                    "Жёстко",
                    "Вежливо",
                    "Деловой"
            };
            new AlertDialog.Builder(ctx)
                    .setTitle("Draft a Reply (NaviEngine ИИ)")
                    .setItems(labels, (d, which) -> {
                        String chosenTone = labels[which];
                        String fullCtx = contextDump;
                        if (!currentDraft.isEmpty()) {
                            fullCtx = fullCtx + "\n\nЧерновик/набросок пользователя: " + currentDraft;
                        }
                        Toast.makeText(ctx, "Генерация ответа (" + chosenTone + ")...", Toast.LENGTH_SHORT).show();
                        NaviAiClient.draftReply(fullCtx, chosenTone, new NaviAiClient.Callback() {
                            @Override
                            public void onSuccess(String text) {
                                try {
                                    targetEditText.setText(text);
                                    targetEditText.setSelection(text.length());
                                    targetEditText.requestFocus();
                                } catch (Throwable ignored) {
                                }
                            }

                            @Override
                            public void onError(String message) {
                                showCopyableDialog(ctx, "Ошибка Draft a Reply", message);
                            }
                        });
                    })
                    .setNeutralButton("Control Center", (d, w) -> {
                        if (parentFragment != null) {
                            openControlCenter(parentFragment);
                        }
                    })
                    .setNegativeButton("Отмена", null)
                    .show();
        } catch (Throwable ignored) {
        }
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

    public static void attachNicegramBottomBar(BaseFragment host, View rootFragmentView) {
        try {
            if (host == null || !(rootFragmentView instanceof FrameLayout)) {
                return;
            }
            FrameLayout frame = (FrameLayout) rootFragmentView;
            View existing = frame.findViewWithTag(BOTTOM_BAR_TAG);
            if (!NaviConfig.isNicegramBottomBar()) {
                if (existing != null) {
                    existing.setVisibility(View.GONE);
                }
                return;
            }
            if (existing != null) {
                existing.setVisibility(View.VISIBLE);
                return;
            }
            Context ctx = frame.getContext();
            LinearLayout bar = new LinearLayout(ctx);
            bar.setTag(BOTTOM_BAR_TAG);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setGravity(Gravity.CENTER);
            bar.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(6), AndroidUtilities.dp(10), AndroidUtilities.dp(6));

            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.RECTANGLE);
            bg.setCornerRadius(AndroidUtilities.dp(22));
            bg.setColor(NaviConfig.getCardColor());
            bg.setStroke(AndroidUtilities.dp(1), Color.parseColor("#33FFFFFF"));
            bar.setBackground(bg);
            bar.setElevation(AndroidUtilities.dp(6));

            bar.addView(makePillItem(ctx, "Избранное", v -> {
                try {
                    Bundle args = new Bundle();
                    args.putLong("user_id", UserConfig.getInstance(host.getCurrentAccount()).getClientUserId());
                    host.presentFragment(new ChatActivity(args));
                } catch (Throwable ignored) {
                }
            }));
            bar.addView(makePillItem(ctx, "Ghost", v -> {
                try {
                    host.presentFragment(new NekoGhostModeActivity());
                } catch (Throwable ignored) {
                }
            }));
            bar.addView(makePillItem(ctx, "NAVI AI", v -> openControlCenter(host)));
            bar.addView(makePillItem(ctx, "Настройки", v -> {
                try {
                    host.presentFragment(new SettingsActivity());
                } catch (Throwable ignored) {
                }
            }));

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
            );
            lp.bottomMargin = AndroidUtilities.dp(14) + AndroidUtilities.navigationBarHeight;
            frame.addView(bar, lp);
        } catch (Throwable ignored) {
        }
    }

    public static void updateNicegramBottomBarVisibility(View rootFragmentView) {
        try {
            if (!(rootFragmentView instanceof FrameLayout)) return;
            View existing = ((FrameLayout) rootFragmentView).findViewWithTag(BOTTOM_BAR_TAG);
            if (existing != null) {
                existing.setVisibility(NaviConfig.isNicegramBottomBar() ? View.VISIBLE : View.GONE);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onMessageDeleted(long chatId, int msgId, TLRPC.Message message) {
        try {
            if (message == null) return;
            long senderId = 0;
            if (message.from_id != null) {
                if (message.from_id.user_id != 0) senderId = message.from_id.user_id;
                else if (message.from_id.chat_id != 0) senderId = -message.from_id.chat_id;
                else if (message.from_id.channel_id != 0) senderId = -message.from_id.channel_id;
            }
            String text = message.message != null ? message.message : "";
            String mediaPath = message.attachPath != null ? message.attachPath : "";
            if (!text.isEmpty() || !mediaPath.isEmpty()) {
                NaviDatabase.getInstance().insertDeletedLog(chatId, msgId, senderId, text, mediaPath);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onUserSnapshot(TLRPC.User oldUser, TLRPC.User newUser) {
        try {
            if (oldUser == null || newUser == null || oldUser.id != newUser.id) return;
            if (!NaviConfig.isWatchlistEnabled()) return;
            String oldU = UserObject.getPublicUsername(oldUser);
            String newU = UserObject.getPublicUsername(newUser);
            if (oldU != null && newU != null && !oldU.equals(newU)) {
                NaviDatabase.getInstance().insertProfileHistory(newUser.id, "username", oldU, newU);
            }
            String oldName = ((oldUser.first_name != null ? oldUser.first_name : "") + " " + (oldUser.last_name != null ? oldUser.last_name : "")).trim();
            String newName = ((newUser.first_name != null ? newUser.first_name : "") + " " + (newUser.last_name != null ? newUser.last_name : "")).trim();
            if (!oldName.isEmpty() && !newName.isEmpty() && !oldName.equals(newName)) {
                NaviDatabase.getInstance().insertProfileHistory(newUser.id, "name", oldName, newName);
            }
        } catch (Throwable ignored) {
        }
    }

    private static TextView makePillItem(Context ctx, String label, View.OnClickListener click) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor("NAVI AI".equals(label) ? NaviConfig.getAccentColor() : NaviConfig.getTextColor());
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(AndroidUtilities.dp(10), AndroidUtilities.dp(5), AndroidUtilities.dp(10), AndroidUtilities.dp(5));
        tv.setOnClickListener(click);
        return tv;
    }

    private static List<String> extractMessageTexts(List<MessageObject> messages, int maxCount, boolean chronological) {
        List<String> list = new ArrayList<>();
        if (messages == null || messages.isEmpty()) return list;
        int limit = Math.min(messages.size(), maxCount);
        for (int i = 0; i < limit; i++) {
            MessageObject mo = messages.get(i);
            if (mo == null) continue;
            CharSequence cs = mo.messageText;
            String raw = (mo.messageOwner != null && mo.messageOwner.message != null && !mo.messageOwner.message.isEmpty())
                    ? mo.messageOwner.message
                    : (cs != null ? cs.toString() : "");
            if (raw != null && !raw.trim().isEmpty()) {
                list.add(raw.trim());
            }
        }
        if (chronological) {
            Collections.reverse(list);
        }
        return list;
    }

    private static String buildChatDump(String title, List<MessageObject> messages, int maxMessages) {
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        sb.append("# Chat: ").append(title != null ? title : "Telegram").append("\n");
        sb.append("# Exported: ").append(sdf.format(new Date())).append("\n\n");
        if (messages != null && !messages.isEmpty()) {
            List<MessageObject> slice = new ArrayList<>();
            int count = Math.min(messages.size(), maxMessages);
            for (int i = 0; i < count; i++) {
                MessageObject mo = messages.get(i);
                if (mo != null && mo.messageOwner != null && mo.messageOwner.message != null && !mo.messageOwner.message.trim().isEmpty()) {
                    slice.add(mo);
                }
            }
            Collections.reverse(slice);
            for (MessageObject mo : slice) {
                long sender = mo.getSenderId();
                String prefix = mo.isOutOwner() ? "[Я]" : ("[ID:" + sender + "]");
                sb.append(prefix).append(": ").append(mo.messageOwner.message.trim()).append("\n");
            }
        }
        return sb.toString();
    }

    private static void showCopyableDialog(Context ctx, String title, String content) {
        new AlertDialog.Builder(ctx)
                .setTitle(title)
                .setMessage(content)
                .setPositiveButton("Копировать", (d, w) -> {
                    AndroidUtilities.addToClipboard(content);
                    Toast.makeText(ctx, "Скопировано", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }
}
