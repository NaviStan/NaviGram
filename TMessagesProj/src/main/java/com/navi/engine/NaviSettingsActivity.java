package com.navi.engine;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;

import java.util.List;

public class NaviSettingsActivity extends BaseFragment {

    private LinearLayout container;

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(org.telegram.messenger.R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle("NAVI Engine");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        ScrollView scrollView = new ScrollView(context);
        scrollView.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));

        container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        container.setPadding(pad, pad, pad, pad);
        scrollView.addView(container);

        rebuildContent(context);

        fragmentView = scrollView;
        return fragmentView;
    }

    private void rebuildContent(Context context) {
        container.removeAllViews();

        addHeader(context, "Гибридный ИИ-пульт (OpenRouter + Ollama)");
        addItem(context, "ИИ-провайдер", NaviConfig.getAiProvider(context), v -> {
            String next = NaviConfig.PROVIDER_OPENROUTER.equals(NaviConfig.getAiProvider(context))
                    ? NaviConfig.PROVIDER_OLLAMA : NaviConfig.PROVIDER_OPENROUTER;
            NaviConfig.setAiProvider(context, next);
            rebuildContent(context);
        });
        addItem(context, "OpenRouter API Key",
                NaviConfig.getOpenRouterApiKey(context).isEmpty() ? "Не задан" : "•••••••• (задан)",
                v -> promptText(context, "OpenRouter API Key", NaviConfig.getOpenRouterApiKey(context), true, val -> {
                    NaviConfig.setOpenRouterApiKey(context, val);
                    rebuildContent(context);
                }));
        addItem(context, "OpenRouter модель", NaviConfig.getOpenRouterModel(context),
                v -> promptText(context, "OpenRouter модель (:free)", NaviConfig.getOpenRouterModel(context), false, val -> {
                    NaviConfig.setOpenRouterModel(context, val);
                    rebuildContent(context);
                }));
        addItem(context, "Ollama URL", NaviConfig.getOllamaUrl(context),
                v -> promptText(context, "Ollama API URL", NaviConfig.getOllamaUrl(context), false, val -> {
                    NaviConfig.setOllamaUrl(context, val);
                    rebuildContent(context);
                }));
        addItem(context, "Ollama модель", NaviConfig.getOllamaModel(context),
                v -> promptText(context, "Ollama модель", NaviConfig.getOllamaModel(context), false, val -> {
                    NaviConfig.setOllamaModel(context, val);
                    rebuildContent(context);
                }));

        addHeader(context, "OSINT-модуль");
        addItem(context, "OSINT API URL", NaviConfig.getOsintApiUrl(context),
                v -> promptText(context, "OSINT API URL", NaviConfig.getOsintApiUrl(context), false, val -> {
                    NaviConfig.setOsintApiUrl(context, val);
                    rebuildContent(context);
                }));

        addHeader(context, "Трекер и Радар (navi_local.db)");
        addItem(context, "Трекер профилей и онлайна", NaviConfig.isTrackerEnabled(context) ? "Включён" : "Выключен", v -> {
            NaviConfig.setTrackerEnabled(context, !NaviConfig.isTrackerEnabled(context));
            rebuildContent(context);
        });
        addItem(context, "Радар ключевых слов / RegEx", NaviConfig.isRadarEnabled(context) ? "Включён" : "Выключен", v -> {
            NaviConfig.setRadarEnabled(context, !NaviConfig.isRadarEnabled(context));
            rebuildContent(context);
        });
        addItem(context, "Добавить правило Радара", "Ключевое слово или RegEx",
                v -> promptText(context, "Новое правило (prefix regex: для RegEx)", "", false, val -> {
                    if (!val.trim().isEmpty()) {
                        boolean isRegex = val.startsWith("regex:");
                        String pattern = isRegex ? val.substring(6).trim() : val.trim();
                        NaviDatabase.getInstance(context).addRadarRule(pattern, isRegex);
                        Toast.makeText(context, "Правило добавлено", Toast.LENGTH_SHORT).show();
                    }
                }));
        addItem(context, "FTS5-поиск по Радару и удалённым", "Полнотекстовый поиск",
                v -> promptText(context, "Поиск (FTS5)", "", false, query -> {
                    List<String> hits = NaviDatabase.getInstance(context).searchRadarFts(query, 50);
                    String msg = hits.isEmpty() ? "Ничего не найдено" : String.join("\n\n", hits);
                    new AlertDialog.Builder(context)
                            .setTitle("Результаты FTS5")
                            .setMessage(msg)
                            .setPositiveButton("OK", null)
                            .show();
                }));
        addItem(context, "Экспорт логов Радара в JSON", "Скопировать в буфер обмена", v -> {
            String json = NaviDatabase.getInstance(context).exportRadarLogsToJson();
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("navi_radar_logs.json", json));
                Toast.makeText(context, "JSON скопирован в буфер", Toast.LENGTH_SHORT).show();
            }
        });

        addHeader(context, "Приватность и Безопасность");
        addItem(context, "Очистка EXIF перед отправкой фото", NaviConfig.isStripExifEnabled(context) ? "Включена" : "Выключена", v -> {
            NaviConfig.setStripExifEnabled(context, !NaviConfig.isStripExifEnabled(context));
            rebuildContent(context);
        });
        addItem(context, "Запрет P2P в звонках (relay-only)", NaviConfig.isRelayOnlyCalls(context) ? "Включён" : "Выключен", v -> {
            NaviConfig.setRelayOnlyCalls(context, !NaviConfig.isRelayOnlyCalls(context));
            rebuildContent(context);
        });
        addItem(context, "Panic Wipe (Очистить navi_local.db)", "Безвозвратно удалить локальную базу NAVI", v -> {
            new AlertDialog.Builder(context)
                    .setTitle("Panic Wipe")
                    .setMessage("Удалить все записи трекера, досье, радара и OSINT из navi_local.db?")
                    .setPositiveButton("Очистить", (d, w) -> {
                        NaviPrivacyUtils.panicWipe(context);
                        Toast.makeText(context, "navi_local.db полностью очищена", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("Отмена", null)
                    .show();
        });
    }

    private void addHeader(Context context, String title) {
        TextView tv = new TextView(context);
        tv.setText(title);
        tv.setTextSize(14);
        tv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlueHeader));
        tv.setPadding(dp(4), dp(14), dp(4), dp(6));
        container.addView(tv);
    }

    private void addItem(Context context, String title, String subtitle, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(2);
        row.setLayoutParams(lp);
        row.setOnClickListener(onClick);

        TextView t1 = new TextView(context);
        t1.setText(title);
        t1.setTextSize(16);
        t1.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        row.addView(t1);

        TextView t2 = new TextView(context);
        t2.setText(subtitle);
        t2.setTextSize(13);
        t2.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        row.addView(t2);

        container.addView(row);
    }

    private interface TextCallback {
        void onSubmit(String value);
    }

    private void promptText(Context context, String title, String current, boolean isSecret, TextCallback cb) {
        EditText et = new EditText(context);
        et.setText(current);
        if (isSecret) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        new AlertDialog.Builder(context)
                .setTitle(title)
                .setView(et)
                .setPositiveButton("Сохранить", (d, w) -> cb.onSubmit(et.getText().toString()))
                .setNegativeButton("Отмена", null)
                .show();
    }

    private int dp(int value) {
        return org.telegram.messenger.AndroidUtilities.dp(value);
    }
}
