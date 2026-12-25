package com.navi.engine;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.widget.Toast;

public class NaviUiHelper {

    public static void showAiAnalyzeDialog(Context context, String messageText) {
        if (messageText == null || messageText.trim().isEmpty()) {
            Toast.makeText(context, "Нет текста для ИИ-анализа", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] items = new String[]{"Выжимка", "Перевод", "Вариант ответа", "OCR / Анализ"};
        NaviAiClient.Mode[] modes = new NaviAiClient.Mode[]{
                NaviAiClient.Mode.SUMMARY,
                NaviAiClient.Mode.TRANSLATE,
                NaviAiClient.Mode.REPLY,
                NaviAiClient.Mode.OCR_ANALYZE
        };
        new AlertDialog.Builder(context)
                .setTitle("ИИ-анализ (NAVI)")
                .setItems(items, (dialog, which) -> {
                    Toast.makeText(context, "NAVI ИИ обрабатывает...", Toast.LENGTH_SHORT).show();
                    NaviAiClient.analyzeMessage(context, messageText, modes[which], new NaviAiClient.Callback() {
                        @Override
                        public void onSuccess(String result) {
                            showResultDialog(context, "NAVI ИИ — " + items[which], result);
                        }

                        @Override
                        public void onError(String error) {
                            showResultDialog(context, "Ошибка NAVI ИИ", error);
                        }
                    });
                })
                .show();
    }

    public static void showDraftReplyDialog(Context context, String messageText) {
        if (messageText == null || messageText.trim().isEmpty()) {
            Toast.makeText(context, "Нет текста для генерации ответа", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] tones = new String[]{"Дружелюбный", "Деловой", "Краткий", "Официальный", "С юмором"};
        new AlertDialog.Builder(context)
                .setTitle("Draft a Reply — выберите тон")
                .setItems(tones, (dialog, which) -> {
                    Toast.makeText(context, "Генерирую ответ (" + tones[which] + ")...", Toast.LENGTH_SHORT).show();
                    NaviAiClient.draftReplyWithTone(context, messageText, tones[which], new NaviAiClient.Callback() {
                        @Override
                        public void onSuccess(String result) {
                            showResultDialog(context, "Черновик ответа (" + tones[which] + ")", result);
                        }

                        @Override
                        public void onError(String error) {
                            showResultDialog(context, "Ошибка Draft a Reply", error);
                        }
                    });
                })
                .show();
    }

    public static void runOsintLookup(Context context, String query, long targetUserId) {
        if (query == null || query.trim().isEmpty()) {
            Toast.makeText(context, "Пустой запрос для OSINT", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(context, "OSINT-запрос...", Toast.LENGTH_SHORT).show();
        NaviOsintClient.lookup(context, query.trim(), targetUserId, new NaviOsintClient.Callback() {
            @Override
            public void onSuccess(String result) {
                showResultDialog(context, "OSINT: " + query, result);
            }

            @Override
            public void onError(String error) {
                showResultDialog(context, "Ошибка OSINT", error);
            }
        });
    }

    public static void showDossierDialog(Context context, long userId) {
        String summary = NaviDatabase.getInstance(context).buildDossierSummary(userId);
        showResultDialog(context, "Досье (NAVI)", summary);
    }

    public static void toggleTrackerTag(Context context, long userId, String username, String firstName, String lastName) {
        boolean nowTracked = NaviDatabase.getInstance(context)
                .toggleTrackedAccount(userId, username, firstName, lastName, null, "tracked");
        Toast.makeText(
                context,
                nowTracked ? "Метка трекера NAVI включена" : "Метка трекера NAVI снята",
                Toast.LENGTH_SHORT
        ).show();
    }

    private static void showResultDialog(Context context, String title, String content) {
        new AlertDialog.Builder(context)
                .setTitle(title)
                .setMessage(content)
                .setPositiveButton("Копировать", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText(title, content));
                        Toast.makeText(context, "Скопировано", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }
}
