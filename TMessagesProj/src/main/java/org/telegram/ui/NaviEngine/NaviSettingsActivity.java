package org.telegram.ui.NaviEngine;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildVars;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;

import tw.nekomimi.nekogram.NekoConfig;
import tw.nekomimi.nekogram.utils.AyuGhostConfig;

public final class NaviSettingsActivity extends BaseFragment {

    private ScrollView rootScroll;
    private LinearLayout container;

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle("NaviGram Control Center");
        actionBar.setBackgroundColor(NaviConfig.getBgColor());
        actionBar.setTitleColor(NaviConfig.getTextColor());
        actionBar.setItemsColor(NaviConfig.getTextColor(), false);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        rootScroll = new ScrollView(context);
        container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(16), dp(12), dp(16), dp(28));
        rootScroll.addView(container);

        rebuild(context);

        fragmentView = rootScroll;
        return fragmentView;
    }

    private void rebuild(Context ctx) {
        rootScroll.setBackgroundColor(NaviConfig.getBgColor());
        if (actionBar != null) {
            actionBar.setBackgroundColor(NaviConfig.getBgColor());
        }
        container.removeAllViews();

        // Hero Banner
        LinearLayout banner = createCard(ctx);
        banner.setBackground(roundRect(NaviConfig.getAccentColor(), dp(16)));
        TextView bTitle = new TextView(ctx);
        bTitle.setText("NaviEngine v4.0 • Cloud-First");
        bTitle.setTextColor(Color.WHITE);
        bTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        bTitle.setTypeface(Typeface.DEFAULT_BOLD);
        banner.addView(bTitle);

        TextView bSub = new TextView(ctx);
        bSub.setText("Unified Hub v6.0 • Lean Core • Server Bridge • Ghost Pro • EXIF • Watchlist");
        bSub.setTextColor(Color.parseColor("#E2E8F0"));
        bSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        bSub.setPadding(0, dp(4), 0, dp(8));
        banner.addView(bSub);

        TextView openHubBtn = createActionButton(ctx, ctx.getString(R.string.NaviOpenHub), Color.parseColor("#0F172A"));
        openHubBtn.setOnClickListener(v -> navigram.NaviUiHooks.openHub(this));
        banner.addView(openHubBtn);
        container.addView(banner, marginBottom(dp(14)));

        // 1. AI HUB
        addSectionHeader(ctx, "AI HUB (GEMINI & OPENROUTER)");
        LinearLayout aiCard = createCard(ctx);

        addRow(ctx, aiCard, "Активный провайдер ИИ",
                formatProviderLabel(NaviConfig.getAiProvider()),
                v -> showChoiceDialog(ctx, "Выберите провайдер ИИ",
                        new String[]{"Google Gemini (Cloud-First)", "OpenRouter (Cloud Fallback)", "Локальный мост (Bridge)"},
                        which -> {
                            if (which == 0) NaviConfig.setAiProvider(NaviConfig.PROVIDER_GEMINI);
                            else if (which == 1) NaviConfig.setAiProvider(NaviConfig.PROVIDER_OPENROUTER);
                            else NaviConfig.setAiProvider(NaviConfig.PROVIDER_BRIDGE);
                            rebuild(ctx);
                        }));

        addDivider(ctx, aiCard);
        addRow(ctx, aiCard, "Google Gemini API Key",
                NaviConfig.getGeminiApiKey().isEmpty() ? "Не задан (нажмите для ввода)" : "•••••••••••• (ключ сохранён)",
                v -> promptText(ctx, "Google Gemini API Key", NaviConfig.getGeminiApiKey(), true, null, val -> {
                    NaviConfig.setGeminiApiKey(val);
                    rebuild(ctx);
                }));

        addDivider(ctx, aiCard);
        addRow(ctx, aiCard, "OpenRouter API Key",
                NaviConfig.getOpenRouterKey().isEmpty() ? "Не задан (резервный облачный ключ)" : "•••••••••••• (ключ сохранён)",
                v -> promptText(ctx, "OpenRouter API Key", NaviConfig.getOpenRouterKey(), true, null, val -> {
                    NaviConfig.setOpenRouterKey(val);
                    rebuild(ctx);
                }));

        addDivider(ctx, aiCard);
        addRow(ctx, aiCard, "Модель ИИ", NaviConfig.getAiModel(),
                v -> promptText(ctx, "Модель ИИ", NaviConfig.getAiModel(), false,
                        new String[]{NaviConfig.MODEL_GEMINI_FLASH, NaviConfig.MODEL_GEMINI_PRO, NaviConfig.MODEL_OPENROUTER_AUTO},
                        val -> {
                            NaviConfig.setAiModel(val);
                            rebuild(ctx);
                        }));

        addDivider(ctx, aiCard);
        addRow(ctx, aiCard, "Тон ответов по умолчанию", NaviConfig.getAiTone(),
                v -> promptText(ctx, "Тон ответов ИИ", NaviConfig.getAiTone(), false,
                        new String[]{"кратко и по делу", "вежливо", "жёстко", "деловой"},
                        val -> {
                            NaviConfig.setAiTone(val);
                            rebuild(ctx);
                        }));

        addDivider(ctx, aiCard);
        addRow(ctx, aiCard, "Локальный мост (опционально)",
                NaviConfig.getBridgeUrl().isEmpty() ? "Выключен (автономный облачный режим)" : NaviConfig.getBridgeUrl(),
                v -> promptText(ctx, "Bridge URL (пусто = выкл)", NaviConfig.getBridgeUrl(), false,
                        new String[]{"", NaviConfig.BRIDGE_PRESET_LAN, NaviConfig.BRIDGE_PRESET_LOCAL},
                        val -> {
                            NaviConfig.setBridgeUrl(val);
                            rebuild(ctx);
                        }));

        TextView testAiBtn = createActionButton(ctx, "Проверить ИИ (статус и пинг)", NaviConfig.getAccentColor());
        testAiBtn.setOnClickListener(v -> {
            testAiBtn.setText("Проверка соединения с ИИ...");
            NaviAiClient.checkHealth(new NaviAiClient.Callback() {
                @Override
                public void onSuccess(String text) {
                    testAiBtn.setText("Проверить ИИ (статус и пинг)");
                    showInfoDialog(ctx, "Статус ИИ", text);
                }

                @Override
                public void onError(String message) {
                    testAiBtn.setText("Проверить ИИ (статус и пинг)");
                    showInfoDialog(ctx, "Ошибка проверки ИИ", message);
                }
            });
        });
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = dp(10);
        aiCard.addView(testAiBtn, btnLp);
        container.addView(aiCard, marginBottom(dp(14)));

        // 2. OSINT / RADAR
        addSectionHeader(ctx, "OSINT & РАДАР (NAVI_ENGINE.DB)");
        LinearLayout dbCard = createCard(ctx);
        NaviDatabase db = NaviDatabase.getInstance();
        int cntOsint = db.countRows("osint_cache");
        int cntWatch = db.countRows("watchlist");
        int cntDeleted = db.countRows("deleted_log");
        int cntProfile = db.countRows("profile_history");

        TextView statsTv = new TextView(ctx);
        statsTv.setText("Кеш OSINT: " + cntOsint
                + "  •  Watchlist: " + cntWatch
                + "\nУдалённые сообщения: " + cntDeleted
                + "  •  История профилей: " + cntProfile);
        statsTv.setTextColor(NaviConfig.getTextColor());
        statsTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        statsTv.setPadding(dp(4), dp(4), dp(4), dp(10));
        dbCard.addView(statsTv);

        addDivider(ctx, dbCard);
        addRow(ctx, dbCard, "Очистить кеш OSINT", "Удалить сохранённые результаты проверок (" + cntOsint + ")", v -> {
            db.clearOsintCache();
            Toast.makeText(ctx, "Кеш OSINT очищен", Toast.LENGTH_SHORT).show();
            rebuild(ctx);
        });

        addDivider(ctx, dbCard);
        addRow(ctx, dbCard, "Экспорт базы navi_engine.db", "Сохранить копию SQLite БД в Downloads / Documents", v -> {
            String path = db.exportDatabaseFile();
            if (path != null) {
                showInfoDialog(ctx, "База экспортирована", "Файл сохранён:\n" + path);
            } else {
                Toast.makeText(ctx, "Не удалось экспортировать БД", Toast.LENGTH_SHORT).show();
            }
        });

        addDivider(ctx, dbCard);
        addRow(ctx, dbCard, "Полная очистка БД (Panic Wipe)", "Удалить все таблицы navi_engine.db", v -> {
            new AlertDialog.Builder(ctx)
                    .setTitle("Очистить navi_engine.db?")
                    .setMessage("Все записи OSINT, Watchlist, удалённых сообщений и истории профилей будут удалены.")
                    .setPositiveButton("Очистить", (d, w) -> {
                        db.clearAll();
                        Toast.makeText(ctx, "База navi_engine.db очищена", Toast.LENGTH_SHORT).show();
                        rebuild(ctx);
                    })
                    .setNegativeButton("Отмена", null)
                    .show();
        });
        container.addView(dbCard, marginBottom(dp(14)));

        // 3. ONE-TAP PRIVACY / GHOST PRO
        addSectionHeader(ctx, "ONE-TAP PRIVACY & GHOST PRO");
        LinearLayout privCard = createCard(ctx);

        boolean allOn = NaviConfig.isGhostPro() && NaviConfig.isStripExif() && NaviConfig.isAutoSaveTtl() && NaviConfig.isWatchlistEnabled();
        TextView masterBtn = createActionButton(ctx,
                allOn ? "🛡 Максимальная защита АКТИВНА (выключить всё)" : "⚡ Включить One-Tap Privacy (всё в 1 клик)",
                allOn ? Color.parseColor("#2E7D32") : NaviConfig.getAccentColor());
        masterBtn.setOnClickListener(v -> {
            boolean target = !allOn;
            NaviConfig.setGhostPro(target);
            NaviConfig.setStripExif(target);
            NaviConfig.setAutoSaveTtl(target);
            NaviConfig.setWatchlistEnabled(target);
            syncForkPrivacyFlags(target, target);
            Toast.makeText(ctx, target ? "One-Tap Privacy активирована" : "Мастер-защита отключена", Toast.LENGTH_SHORT).show();
            rebuild(ctx);
        });
        LinearLayout.LayoutParams masterLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        masterLp.bottomMargin = dp(8);
        privCard.addView(masterBtn, masterLp);

        addToggleRow(ctx, privCard, "Ghost Pro (невидимка + антиреклама)", NaviConfig.isGhostPro(), val -> {
            NaviConfig.setGhostPro(val);
            syncForkPrivacyFlags(val, NaviConfig.isAutoSaveTtl());
            rebuild(ctx);
        });
        addDivider(ctx, privCard);
        addToggleRow(ctx, privCard, "Очистка EXIF / GPS перед отправкой фото", NaviConfig.isStripExif(), val -> {
            NaviConfig.setStripExif(val);
            rebuild(ctx);
        });
        addDivider(ctx, privCard);
        addToggleRow(ctx, privCard, "Автосохранение удалённых и TTL-медиа", NaviConfig.isAutoSaveTtl(), val -> {
            NaviConfig.setAutoSaveTtl(val);
            syncForkPrivacyFlags(NaviConfig.isGhostPro(), val);
            rebuild(ctx);
        });
        addDivider(ctx, privCard);
        addToggleRow(ctx, privCard, "Радар изменений профилей (Watchlist)", NaviConfig.isWatchlistEnabled(), val -> {
            NaviConfig.setWatchlistEnabled(val);
            rebuild(ctx);
        });
        container.addView(privCard, marginBottom(dp(14)));

        // 4. APPEARANCE (NICEGRAM 2026)
        addSectionHeader(ctx, "ВНЕШНИЙ ВИД (NICEGRAM 2026)");
        LinearLayout uiCard = createCard(ctx);
        addRow(ctx, uiCard, "Цветовой пресет", formatThemeLabel(NaviConfig.getThemePreset()),
                v -> showChoiceDialog(ctx, "Пресет оформления",
                        new String[]{"Nicegram Blue", "Stealth Graphite", "Tactical Dark"},
                        which -> {
                            if (which == 0) NaviConfig.setThemePreset(NaviConfig.THEME_NICEGRAM_BLUE);
                            else if (which == 1) NaviConfig.setThemePreset(NaviConfig.THEME_STEALTH_GRAPHITE);
                            else NaviConfig.setThemePreset(NaviConfig.THEME_TACTICAL_DARK);
                            rebuild(ctx);
                        }));
        addDivider(ctx, uiCard);
        addToggleRow(ctx, uiCard, "Компактный нижний бар (Nicegram Bar)", NaviConfig.isNicegramBottomBar(), val -> {
            NaviConfig.setNicegramBottomBar(val);
            rebuild(ctx);
        });
        container.addView(uiCard, marginBottom(dp(14)));

        // 5. BACKUP & DIAGNOSTICS
        addSectionHeader(ctx, "БЭКАП И ДИАГНОСТИКА");
        LinearLayout diagCard = createCard(ctx);
        addRow(ctx, diagCard, "Экспорт настроек в JSON", "Скопировать конфигурацию NaviEngine", v -> showExportDialog(ctx));
        addDivider(ctx, diagCard);
        addRow(ctx, diagCard, "Импорт настроек из JSON", "Вставить JSON-конфигурацию", v -> promptText(ctx, "Вставьте JSON настроек", "", false, null, json -> {
            boolean ok = NaviConfig.importJson(json);
            Toast.makeText(ctx, ok ? "Настройки успешно импортированы" : "Ошибка чтения JSON", Toast.LENGTH_SHORT).show();
            rebuild(ctx);
        }));
        addDivider(ctx, diagCard);
        addRow(ctx, diagCard, "Скопировать диагностику", "Версия сборки, провайдер, статус БД (без API-ключей)", v -> {
            String diag = buildDiagnosticsReport();
            AndroidUtilities.addToClipboard(diag);
            Toast.makeText(ctx, "Диагностика скопирована (ключи скрыты)", Toast.LENGTH_SHORT).show();
        });
        container.addView(diagCard, marginBottom(dp(14)));
    }

    private void syncForkPrivacyFlags(boolean ghostPro, boolean saveTtl) {
        try {
            int acc = UserConfig.selectedAccount;
            AyuGhostConfig.setGhostMode(acc, ghostPro);
            AyuGhostConfig.saveDeletedMessages[acc] = saveTtl;
            AyuGhostConfig.saveTtlMedia[acc] = saveTtl;
            AyuGhostConfig.saveEditedMessages[acc] = saveTtl;
            AyuGhostConfig.putBoolean(acc, "saveDeletedMessages", saveTtl);
            AyuGhostConfig.putBoolean(acc, "saveTtlMedia", saveTtl);
            AyuGhostConfig.putBoolean(acc, "saveEditedMessages", saveTtl);
            if (ghostPro) {
                NekoConfig.hideSponsoredMessage.setConfigBool(true);
                NekoConfig.hideProxySponsorChannel.setConfigBool(true);
                NekoConfig.ignoreContentRestrictions.setConfigBool(true);
            }
        } catch (Throwable ignored) {
        }
    }

    private void showExportDialog(Context ctx) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));
        CheckBox cb = new CheckBox(ctx);
        cb.setText("Включать ключи API (Gemini / OpenRouter)");
        cb.setChecked(false);
        box.addView(cb);

        new AlertDialog.Builder(ctx)
                .setTitle("Экспорт JSON")
                .setView(box)
                .setPositiveButton("Скопировать JSON", (d, w) -> {
                    String json = NaviConfig.exportJson(cb.isChecked());
                    AndroidUtilities.addToClipboard(json);
                    Toast.makeText(ctx, "JSON скопирован в буфер обмена", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private String buildDiagnosticsReport() {
        NaviDatabase db = NaviDatabase.getInstance();
        return "=== NaviGram Diagnostics ===\n"
                + "Engine: NaviGram v6.0 (Unified Hub + Lean Core)\n"
                + "App Version: " + BuildVars.BUILD_VERSION_STRING + "\n"
                + "Android SDK: " + Build.VERSION.SDK_INT + "\n"
                + "AI Provider: " + NaviConfig.getAiProvider() + "\n"
                + "AI Model: " + NaviConfig.getAiModel() + "\n"
                + "Gemini Key Configured: " + (!NaviConfig.getGeminiApiKey().isEmpty()) + "\n"
                + "OpenRouter Key Configured: " + (!NaviConfig.getOpenRouterKey().isEmpty()) + "\n"
                + "Bridge Configured: " + (!NaviConfig.getBridgeUrl().isEmpty()) + "\n"
                + "Theme Preset: " + NaviConfig.getThemePreset() + "\n"
                + "Nicegram Bottom Bar: " + NaviConfig.isNicegramBottomBar() + "\n"
                + "Privacy [ghost=" + NaviConfig.isGhostPro()
                + ", exif=" + NaviConfig.isStripExif()
                + ", ttl=" + NaviConfig.isAutoSaveTtl()
                + ", watchlist=" + NaviConfig.isWatchlistEnabled() + "]\n"
                + "DB Rows [osint=" + db.countRows("osint_cache")
                + ", watchlist=" + db.countRows("watchlist")
                + ", deleted=" + db.countRows("deleted_log")
                + ", history=" + db.countRows("profile_history") + "]";
    }

    private static String formatProviderLabel(String p) {
        if (NaviConfig.PROVIDER_OPENROUTER.equals(p)) return "OpenRouter (Cloud)";
        if (NaviConfig.PROVIDER_BRIDGE.equals(p)) return "Bridge (Локальный мост)";
        return "Google Gemini API (Cloud-First)";
    }

    private static String formatThemeLabel(String t) {
        if (NaviConfig.THEME_STEALTH_GRAPHITE.equals(t)) return "Stealth Graphite";
        if (NaviConfig.THEME_TACTICAL_DARK.equals(t)) return "Tactical Dark";
        return "Nicegram Blue";
    }

    private void addSectionHeader(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(NaviConfig.getAccentColor());
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(4), dp(4), dp(4), dp(6));
        container.addView(tv);
    }

    private LinearLayout createCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(NaviConfig.getCardColor(), dp(16)));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        return card;
    }

    private void addRow(Context ctx, LinearLayout parent, String title, String subtitle, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(4), dp(8), dp(4), dp(8));
        row.setOnClickListener(click);

        TextView t1 = new TextView(ctx);
        t1.setText(title);
        t1.setTextColor(NaviConfig.getTextColor());
        t1.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        row.addView(t1);

        TextView t2 = new TextView(ctx);
        t2.setText(subtitle);
        t2.setTextColor(NaviConfig.getSubTextColor());
        t2.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        t2.setPadding(0, dp(2), 0, 0);
        row.addView(t2);

        parent.addView(row);
    }

    private interface BoolListener {
        void onToggle(boolean newValue);
    }

    private void addToggleRow(Context ctx, LinearLayout parent, String title, boolean checked, BoolListener listener) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(8), dp(4), dp(8));

        TextView t1 = new TextView(ctx);
        t1.setText(title);
        t1.setTextColor(NaviConfig.getTextColor());
        t1.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        row.addView(t1, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = new TextView(ctx);
        badge.setText(checked ? "ВКЛ" : "ВЫКЛ");
        badge.setTextColor(Color.WHITE);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setPadding(dp(10), dp(5), dp(10), dp(5));
        badge.setBackground(roundRect(checked ? NaviConfig.getAccentColor() : Color.parseColor("#334155"), dp(10)));
        row.addView(badge);

        row.setOnClickListener(v -> listener.onToggle(!checked));
        parent.addView(row);
    }

    private void addDivider(Context ctx, LinearLayout parent) {
        View div = new View(ctx);
        div.setBackgroundColor(Color.parseColor("#22FFFFFF"));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = dp(2);
        lp.bottomMargin = dp(2);
        parent.addView(div, lp);
    }

    private TextView createActionButton(Context ctx, String text, int color) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(12), dp(11), dp(12), dp(11));
        tv.setBackground(roundRect(color, dp(12)));
        return tv;
    }

    private interface IntChoice {
        void onSelect(int index);
    }

    private void showChoiceDialog(Context ctx, String title, String[] options, IntChoice cb) {
        new AlertDialog.Builder(ctx)
                .setTitle(title)
                .setItems(options, (d, which) -> cb.onSelect(which))
                .show();
    }

    private interface TextSubmit {
        void onSubmit(String text);
    }

    private void promptText(Context ctx, String title, String current, boolean secret, String[] presets, TextSubmit cb) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(8));

        EditText et = new EditText(ctx);
        et.setText(current);
        et.setSingleLine(!title.contains("JSON"));
        if (secret) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        box.addView(et);

        if (presets != null && presets.length > 0) {
            LinearLayout chips = new LinearLayout(ctx);
            chips.setOrientation(LinearLayout.VERTICAL);
            chips.setPadding(0, dp(8), 0, 0);
            for (String p : presets) {
                TextView chip = new TextView(ctx);
                chip.setText("Пресет: " + (p.isEmpty() ? "(выключить / пусто)" : p));
                chip.setTextColor(NaviConfig.getAccentColor());
                chip.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
                chip.setPadding(dp(4), dp(6), dp(4), dp(6));
                chip.setOnClickListener(v -> et.setText(p));
                chips.addView(chip);
            }
            box.addView(chips);
        }

        new AlertDialog.Builder(ctx)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("Сохранить", (d, w) -> cb.onSubmit(et.getText().toString()))
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void showInfoDialog(Context ctx, String title, String msg) {
        new AlertDialog.Builder(ctx)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .show();
    }

    private static GradientDrawable roundRect(int color, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(radiusPx);
        gd.setColor(color);
        return gd;
    }

    private static LinearLayout.LayoutParams marginBottom(int px) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = px;
        return lp;
    }

    private static int dp(float v) {
        return AndroidUtilities.dp(v);
    }
}
