package navigram.ui.hub;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.NaviEngine.NaviConfig;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import navigram.NaviUiHooks;
import navigram.agent.NaviCommandProcessor;
import navigram.agent.NaviRole;
import navigram.backup.PortableBackupManager;
import navigram.bridge.NaviAgentClient;
import navigram.bridge.NaviCardModels.NaviBridgeResponse;
import navigram.bridge.NaviSyncManager;
import navigram.connectors.ConnectorBus;
import navigram.connectors.NotificationBridgeService;
import navigram.security.ConnectionProfile;
import navigram.security.SecureConfigStore;
import navigram.storage.NaviDatabase;
import navigram.storage.NaviExecutors;
import tw.nekomimi.nekogram.utils.AyuGhostConfig;

/**
 * Unified NAVI Hub v6.0 Control Center fragment built with native Telegram BaseFragment & Views.
 * Edge-to-edge WindowInsets compatible (Android 12–16).
 */
public final class NaviHubFragment extends BaseFragment {

    private static final String SCREEN_TAG = "navi_hub";
    private static final int REQ_EXPORT_NAVIBAK = 6101;
    private static final int REQ_IMPORT_NAVIBAK = 6102;

    private ScrollView rootScroll;
    private LinearLayout container;
    private LinearLayout cardOutputContainer;
    private LinearLayout feedListContainer;

    private String selectedFeedSource = "all";
    private String currentFeedQuery = "";
    private String lastHealthJson = "{}";
    private boolean lastBridgeOnline = false;

    private char[] pendingBackupPassword;
    private boolean pendingIncludeTokens;

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle(context.getString(R.string.NaviHubTitle));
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
        rootScroll.setClipToPadding(false);
        container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(16), dp(12), dp(16), dp(36));
        rootScroll.addView(container);

        rootScroll.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                bottom = extractBottomInsetApi30(insets);
            } else {
                //noinspection deprecation
                bottom = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(0, 0, 0, bottom);
            return insets;
        });

        fragmentView = rootScroll;
        NaviExecutors.IO_EXECUTOR.execute(() -> {
            SecureConfigStore.getInstance(context).warmUp();
            NaviExecutors.postToMain(() -> {
                if (container != null && getContext() != null) {
                    rebuild(getContext());
                    refreshFeedAsync(getContext());
                }
            });
        });
        rebuild(context);
        return fragmentView;
    }

    @Override
    public void onFragmentDestroy() {
        NaviAgentClient.getInstance(getContext() != null ? getContext() : org.telegram.messenger.ApplicationLoader.applicationContext)
                .cancelScreenCalls(SCREEN_TAG);
        clearPendingPassword();
        super.onFragmentDestroy();
    }

    @Override
    public void onActivityResultFragment(int requestCode, int resultCode, Intent data) {
        super.onActivityResultFragment(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            clearPendingPassword();
            return;
        }
        Uri uri = data.getData();
        Context ctx = getParentActivity() != null ? getParentActivity() : getContext();
        if (ctx == null || pendingBackupPassword == null) {
            return;
        }
        final char[] pwd = pendingBackupPassword;
        final boolean includeTokens = pendingIncludeTokens;
        pendingBackupPassword = null;

        if (requestCode == REQ_EXPORT_NAVIBAK) {
            NaviExecutors.IO_EXECUTOR.execute(() -> {
                PortableBackupManager.BackupResult res;
                try (OutputStream os = ctx.getContentResolver().openOutputStream(uri)) {
                    res = os == null
                            ? new PortableBackupManager.BackupResult(false, "Cannot open output stream", 0, 0)
                            : PortableBackupManager.exportToStream(ctx, os, pwd, includeTokens);
                } catch (Exception e) {
                    res = new PortableBackupManager.BackupResult(false, e.getMessage(), 0, 0);
                } finally {
                    Arrays.fill(pwd, '\0');
                }
                final PortableBackupManager.BackupResult fRes = res;
                NaviExecutors.postToMain(() -> Toast.makeText(
                        ctx,
                        fRes.ok ? ctx.getString(R.string.NaviBackupExportOk) : ctx.getString(R.string.NaviBackupError, fRes.message),
                        Toast.LENGTH_LONG
                ).show());
            });
        } else if (requestCode == REQ_IMPORT_NAVIBAK) {
            NaviExecutors.IO_EXECUTOR.execute(() -> {
                PortableBackupManager.BackupResult res;
                try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
                    res = is == null
                            ? new PortableBackupManager.BackupResult(false, "Cannot open input stream", 0, 0)
                            : PortableBackupManager.importFromStream(ctx, is, -1L, pwd);
                } catch (Exception e) {
                    res = new PortableBackupManager.BackupResult(false, e.getMessage(), 0, 0);
                } finally {
                    Arrays.fill(pwd, '\0');
                }
                final PortableBackupManager.BackupResult fRes = res;
                NaviExecutors.postToMain(() -> {
                    Toast.makeText(
                            ctx,
                            fRes.ok ? ctx.getString(R.string.NaviBackupImportOk) : ctx.getString(R.string.NaviBackupError, fRes.message),
                            Toast.LENGTH_LONG
                    ).show();
                    if (fRes.ok && getContext() != null) {
                        rebuild(getContext());
                        refreshFeedAsync(getContext());
                    }
                });
            });
        }
    }

    private void rebuild(Context ctx) {
        SecureConfigStore store = SecureConfigStore.getInstance(ctx);
        int bg = NaviConfig.getBgColor();
        int card = NaviConfig.getCardColor();
        int accent = NaviConfig.getAccentColor();
        int text = NaviConfig.getTextColor();
        int sub = NaviConfig.getSubTextColor();

        rootScroll.setBackgroundColor(bg);
        actionBar.setBackgroundColor(bg);
        container.removeAllViews();

        // Hero Banner
        LinearLayout hero = createCard(ctx, accent);
        TextView hTitle = new TextView(ctx);
        hTitle.setText(ctx.getString(R.string.NaviHubTitle)
                + (NaviAgentClient.isMockEffective(ctx) ? " • " + ctx.getString(R.string.NaviMockModeBadge) : ""));
        hTitle.setTextColor(Color.WHITE);
        hTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        hTitle.setTypeface(Typeface.DEFAULT_BOLD);
        hero.addView(hTitle);

        TextView hSub = new TextView(ctx);
        hSub.setText(R.string.NaviHubSubtitle);
        hSub.setTextColor(Color.parseColor("#E2E8F0"));
        hSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        hero.addView(hSub);
        container.addView(hero, marginBottom(dp(12)));

        // Keystore reauth warning banner
        if (store.isNeedReauth()) {
            LinearLayout warn = createCard(ctx, Color.parseColor("#7F1D1D"));
            TextView wTv = new TextView(ctx);
            wTv.setText(R.string.NaviNeedReauthBanner);
            wTv.setTextColor(Color.WHITE);
            wTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            warn.addView(wTv);
            warn.setOnClickListener(v -> promptSecret(ctx, ctx.getString(R.string.NaviBridgeTokenLabel),
                    SecureConfigStore.KEY_BRIDGE_TOKEN, () -> {
                        store.clearNeedReauth();
                        rebuild(ctx);
                    }));
            container.addView(warn, marginBottom(dp(12)));
        }

        // 1. STATUS BAR
        addSectionHeader(ctx, R.string.NaviSectionStatus, accent);
        LinearLayout statusCard = createCard(ctx, card);
        TextView statusSummary = new TextView(ctx);
        statusSummary.setText(buildStatusLine(ctx, store, null, 0, 0, 0));
        statusSummary.setTextColor(text);
        statusSummary.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        statusCard.addView(statusSummary);

        NaviExecutors.DB_EXECUTOR.execute(() -> {
            NaviDatabase db = NaviDatabase.getInstance(ctx);
            int pSync = db.countRows("pending_sync");
            int evCnt = db.countRows("unified_events");
            int wCnt = db.countRows("watchlist");
            int delCnt = db.countRows("deleted_log");
            String line = buildStatusLine(ctx, store, lastHealthJson, pSync, evCnt, wCnt)
                    + "\nDeleted/TTL: " + delCnt + " • Edits: " + db.countRows("message_edit_history");
            NaviExecutors.postToMain(() -> statusSummary.setText(line));
        });

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView healthBtn = actionBtn(ctx, R.string.NaviCheckHealth, accent);
        healthBtn.setOnClickListener(v -> NaviAgentClient.getInstance(ctx).getHealth(true, SCREEN_TAG, res -> {
            lastBridgeOnline = res.ok;
            lastHealthJson = res.rawDataJson;
            showResponseCard(ctx, res);
            rebuild(ctx);
        }));
        LinearLayout.LayoutParams blp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        blp1.rightMargin = dp(6);
        btnRow.addView(healthBtn, blp1);

        TextView syncBtn = actionBtn(ctx, R.string.NaviSyncNow, Color.parseColor("#334155"));
        syncBtn.setOnClickListener(v -> NaviCommandProcessor.execute(ctx, "/sync", SCREEN_TAG, res -> {
            showResponseCard(ctx, res);
            rebuild(ctx);
        }));
        btnRow.addView(syncBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(10);
        statusCard.addView(btnRow, rowLp);
        container.addView(statusCard, marginBottom(dp(12)));

        // 2. CONNECTION PROFILES (1-TAP)
        addSectionHeader(ctx, R.string.NaviSectionProfiles, accent);
        LinearLayout profCard = createCard(ctx, card);
        ConnectionProfile activeProfile = store.getConnectionProfile();
        addChoicePillRow(ctx, profCard, new String[]{
                ctx.getString(R.string.NaviProfileLocal),
                ctx.getString(R.string.NaviProfileLan),
                ctx.getString(R.string.NaviProfileCloud)
        }, activeProfile == ConnectionProfile.LOCAL ? 0 : (activeProfile == ConnectionProfile.LAN ? 1 : 2), accent, idx -> {
            ConnectionProfile p = idx == 0 ? ConnectionProfile.LOCAL : (idx == 1 ? ConnectionProfile.LAN : ConnectionProfile.CLOUD);
            store.setConnectionProfile(p);
            rebuild(ctx);
        });

        ConnectionProfile.ValidationResult vr = ConnectionProfile.validateProfileUrl(activeProfile, store.getActiveBridgeUrl());
        if (vr.lanCleartextWarning) {
            TextView lanWarn = new TextView(ctx);
            lanWarn.setText(R.string.NaviLanCleartextWarning);
            lanWarn.setTextColor(Color.parseColor("#FBBF24"));
            lanWarn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
            lanWarn.setPadding(0, dp(6), 0, dp(4));
            profCard.addView(lanWarn);
        }

        addRow(ctx, profCard, ctx.getString(R.string.NaviBridgeUrlLabel),
                store.getActiveBridgeUrl().isEmpty() ? ctx.getString(R.string.NaviStatusUnset) : store.getActiveBridgeUrl(),
                text, sub, v -> {
                    if (activeProfile == ConnectionProfile.LOCAL) {
                        Toast.makeText(ctx, ConnectionProfile.DEFAULT_LOCAL_URL, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    promptText(ctx, ctx.getString(R.string.NaviBridgeUrlLabel), store.getActiveBridgeUrl(), val -> {
                        ConnectionProfile.ValidationResult check = ConnectionProfile.validateProfileUrl(activeProfile, val);
                        if (!check.valid) {
                            int errRes = activeProfile == ConnectionProfile.CLOUD
                                    ? R.string.NaviCloudHttpsRequired
                                    : R.string.NaviLocalLoopbackRequired;
                            Toast.makeText(ctx, errRes, Toast.LENGTH_LONG).show();
                            return;
                        }
                        if (activeProfile == ConnectionProfile.LAN) {
                            store.setLanBridgeUrl(check.normalizedUrl);
                            if (check.lanCleartextWarning) {
                                Toast.makeText(ctx, R.string.NaviLanCleartextWarning, Toast.LENGTH_LONG).show();
                            }
                        } else {
                            store.setCloudBridgeUrl(check.normalizedUrl);
                        }
                        rebuild(ctx);
                    });
                });

        addRow(ctx, profCard, ctx.getString(R.string.NaviBridgeTokenLabel),
                store.getBridgeTokenCached().isEmpty() ? ctx.getString(R.string.NaviStatusUnset) : "••••••••",
                text, sub, v -> promptSecret(ctx, ctx.getString(R.string.NaviBridgeTokenLabel),
                        SecureConfigStore.KEY_BRIDGE_TOKEN, () -> {
                            store.clearNeedReauth();
                            rebuild(ctx);
                        }));
        container.addView(profCard, marginBottom(dp(12)));

        // 3. COMMAND LINE & SDUI CARD OUTPUT
        addSectionHeader(ctx, R.string.NaviSectionCommand, accent);
        LinearLayout cmdCard = createCard(ctx, card);
        EditText cmdInput = new EditText(ctx);
        cmdInput.setHint(R.string.NaviCommandHint);
        cmdInput.setTextColor(text);
        cmdInput.setHintTextColor(sub);
        cmdCard.addView(cmdInput);

        LinearLayout cmdBtns = new LinearLayout(ctx);
        cmdBtns.setOrientation(LinearLayout.HORIZONTAL);
        TextView runCmdBtn = actionBtn(ctx, R.string.NaviRunCommand, accent);
        runCmdBtn.setOnClickListener(v -> {
            String q = cmdInput.getText().toString().trim();
            NaviCommandProcessor.execute(ctx, q, SCREEN_TAG, res -> showResponseCard(ctx, res));
        });
        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        c1.rightMargin = dp(6);
        cmdBtns.addView(runCmdBtn, c1);

        TextView runAgentBtn = actionBtn(ctx, R.string.NaviRunAgent, Color.parseColor("#334155"));
        runAgentBtn.setOnClickListener(v -> {
            String goal = cmdInput.getText().toString().trim();
            NaviAgentClient.getInstance(ctx).runAgent(goal, SCREEN_TAG, res -> showResponseCard(ctx, res));
        });
        cmdBtns.addView(runAgentBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        cmdCard.addView(cmdBtns);

        cardOutputContainer = new LinearLayout(ctx);
        cardOutputContainer.setOrientation(LinearLayout.VERTICAL);
        cardOutputContainer.setPadding(0, dp(10), 0, 0);
        cmdCard.addView(cardOutputContainer);
        container.addView(cmdCard, marginBottom(dp(12)));

        // 4. UNIFIED EVENTS FEED (FILTER + FTS5 SEARCH)
        addSectionHeader(ctx, R.string.NaviSectionFeed, accent);
        LinearLayout feedCard = createCard(ctx, card);
        final String[] filterIds = {"all", "telegram", "whatsapp", "tiktok", "youtube", "rss", "other"};
        final String[] filterLabels = {
                ctx.getString(R.string.NaviFilterAll),
                ctx.getString(R.string.NaviFilterTelegram),
                ctx.getString(R.string.NaviFilterWhatsApp),
                ctx.getString(R.string.NaviFilterTikTok),
                ctx.getString(R.string.NaviFilterYouTube),
                ctx.getString(R.string.NaviFilterRss),
                ctx.getString(R.string.NaviFilterOther)
        };
        int activeFilterIdx = 0;
        for (int i = 0; i < filterIds.length; i++) {
            if (filterIds[i].equals(selectedFeedSource)) activeFilterIdx = i;
        }
        addChoicePillRow(ctx, feedCard, filterLabels, activeFilterIdx, accent, idx -> {
            selectedFeedSource = filterIds[idx];
            refreshFeedAsync(ctx);
        });

        LinearLayout searchRow = new LinearLayout(ctx);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        EditText searchEt = new EditText(ctx);
        searchEt.setHint(R.string.NaviSearchFeedHint);
        searchEt.setText(currentFeedQuery);
        searchEt.setTextColor(text);
        searchEt.setHintTextColor(sub);
        searchRow.addView(searchEt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView goSearch = actionBtn(ctx, R.string.NaviRunCommand, accent);
        goSearch.setOnClickListener(v -> {
            currentFeedQuery = searchEt.getText().toString().trim();
            refreshFeedAsync(ctx);
        });
        searchRow.addView(goSearch, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        feedCard.addView(searchRow);

        feedListContainer = new LinearLayout(ctx);
        feedListContainer.setOrientation(LinearLayout.VERTICAL);
        feedListContainer.setPadding(0, dp(8), 0, 0);
        feedCard.addView(feedListContainer);
        container.addView(feedCard, marginBottom(dp(12)));

        // 5. ROLES
        addSectionHeader(ctx, R.string.NaviSectionRoles, accent);
        LinearLayout roleCard = createCard(ctx, card);
        NaviRole curRole = NaviRole.fromId(store.getActiveRoleId());
        addChoicePillRow(ctx, roleCard, new String[]{
                ctx.getString(R.string.NaviRoleStandard),
                ctx.getString(R.string.NaviRoleLeeloo),
                ctx.getString(R.string.NaviRoleAnalyst)
        }, curRole.ordinal(), accent, idx -> {
            store.setActiveRoleId(NaviRole.values()[idx].id);
            rebuild(ctx);
        });
        container.addView(roleCard, marginBottom(dp(12)));

        // 6. GRANULAR GHOST MODE
        addSectionHeader(ctx, R.string.NaviSectionGhostGranular, accent);
        LinearLayout ghostCard = createCard(ctx, card);
        int acc = UserConfig.selectedAccount;
        addToggle(ctx, ghostCard, ctx.getString(R.string.NaviGhostReadPackets), AyuGhostConfig.sendReadMessagePackets[acc], text, accent, v -> {
            AyuGhostConfig.sendReadMessagePackets[acc] = v;
            AyuGhostConfig.putBoolean(acc, "sendReadMessagePackets", v);
            rebuild(ctx);
        });
        addToggle(ctx, ghostCard, ctx.getString(R.string.NaviGhostOnlinePackets), AyuGhostConfig.sendOnlinePackets[acc], text, accent, v -> {
            AyuGhostConfig.sendOnlinePackets[acc] = v;
            AyuGhostConfig.putBoolean(acc, "sendOnlinePackets", v);
            rebuild(ctx);
        });
        addToggle(ctx, ghostCard, ctx.getString(R.string.NaviGhostTypingPackets), AyuGhostConfig.sendUploadProgress[acc], text, accent, v -> {
            AyuGhostConfig.sendUploadProgress[acc] = v;
            AyuGhostConfig.putBoolean(acc, "sendUploadProgress", v);
            rebuild(ctx);
        });
        addToggle(ctx, ghostCard, ctx.getString(R.string.NaviGhostStoryPackets), AyuGhostConfig.sendReadStoryPackets[acc], text, accent, v -> {
            AyuGhostConfig.sendReadStoryPackets[acc] = v;
            AyuGhostConfig.putBoolean(acc, "sendReadStoryPackets", v);
            rebuild(ctx);
        });
        addToggle(ctx, ghostCard, ctx.getString(R.string.NaviGhostOfflineAfterOnline), AyuGhostConfig.sendOfflineAfterOnline[acc], text, accent, v -> {
            AyuGhostConfig.sendOfflineAfterOnline[acc] = v;
            AyuGhostConfig.putBoolean(acc, "sendOfflineAfterOnline", v);
            rebuild(ctx);
        });
        addToggle(ctx, ghostCard, ctx.getString(R.string.NaviGhostStripExif), NaviConfig.isStripExif(), text, accent, v -> {
            NaviConfig.setStripExif(v);
            rebuild(ctx);
        });
        addToggle(ctx, ghostCard, ctx.getString(R.string.NaviGhostSaveTtl), NaviConfig.isAutoSaveTtl(), text, accent, v -> {
            NaviConfig.setAutoSaveTtl(v);
            AyuGhostConfig.saveDeletedMessages[acc] = v;
            AyuGhostConfig.saveTtlMedia[acc] = v;
            AyuGhostConfig.saveEditedMessages[acc] = v;
            AyuGhostConfig.putBoolean(acc, "saveDeletedMessages", v);
            AyuGhostConfig.putBoolean(acc, "saveTtlMedia", v);
            AyuGhostConfig.putBoolean(acc, "saveEditedMessages", v);
            rebuild(ctx);
        });
        addToggle(ctx, ghostCard, ctx.getString(R.string.NaviGhostWatchlist), NaviConfig.isWatchlistEnabled(), text, accent, v -> {
            NaviConfig.setWatchlistEnabled(v);
            rebuild(ctx);
        });
        container.addView(ghostCard, marginBottom(dp(12)));

        // 7. CONNECTORS & OVERLAY
        addSectionHeader(ctx, R.string.NaviSectionConnectors, accent);
        LinearLayout connCard = createCard(ctx, card);
        addToggle(ctx, connCard, ctx.getString(R.string.NaviNotificationBridgeToggle), store.isNotificationBridgeEnabled(), text, accent, v -> {
            store.setNotificationBridgeEnabled(v);
            rebuild(ctx);
        });
        addRow(ctx, connCard, ctx.getString(R.string.NaviNotificationBridgeSystem),
                NotificationBridgeService.class.getSimpleName(), text, sub, v -> {
                    try {
                        Intent intent = new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS");
                        if (getParentActivity() != null) {
                            getParentActivity().startActivity(intent);
                        }
                    } catch (Throwable ignored) {
                    }
                });
        addRow(ctx, connCard, ctx.getString(R.string.NaviNotificationAllowlist),
                store.getNotificationAllowlist().size() + " packages", text, sub, v -> {
                    String currentCsv = android.text.TextUtils.join(", ", store.getNotificationAllowlist());
                    promptText(ctx, ctx.getString(R.string.NaviNotificationAllowlist), currentCsv, val -> {
                        Set<String> next = new LinkedHashSet<>();
                        for (String part : val.split(",")) {
                            String p = part.trim();
                            if (!p.isEmpty()) next.add(p);
                        }
                        store.setNotificationAllowlist(next);
                        rebuild(ctx);
                    });
                });
        addToggle(ctx, connCard, ctx.getString(R.string.NaviFloatingBarToggle), store.isFloatingAgentEnabled(), text, accent, v -> {
            store.setFloatingAgentEnabled(v);
            rebuild(ctx);
        });
        if (BuildConfig.NAVI_MOCK_ENABLED) {
            addToggle(ctx, connCard, ctx.getString(R.string.NaviMockToggle), store.isMockModePreferred(), text, accent, v -> {
                store.setMockModePreferred(v);
                rebuild(ctx);
            });
        }
        container.addView(connCard, marginBottom(dp(12)));

        // 8. PORTABILITY & MAINTENANCE
        addSectionHeader(ctx, R.string.NaviSectionMaintenance, accent);
        LinearLayout mCard = createCard(ctx, card);
        addRow(ctx, mCard, ctx.getString(R.string.NaviExportNavibak), "PBKDF2 + AES-256-GCM + SHA-256", text, sub,
                v -> promptBackupPassword(ctx, true));
        addRow(ctx, mCard, ctx.getString(R.string.NaviImportNavibak), "SAF + Schema & SHA-256 verify", text, sub,
                v -> promptBackupPassword(ctx, false));
        addRow(ctx, mCard, ctx.getString(R.string.NaviManualBridgeBackup), "POST /core/backup", text, sub,
                v -> NaviAgentClient.getInstance(ctx).triggerBackup(SCREEN_TAG, res -> showResponseCard(ctx, res)));
        addRow(ctx, mCard, ctx.getString(R.string.NaviClearCaches), "OSINT & connector dedup cache", text, sub, v -> {
            NaviExecutors.DB_EXECUTOR.execute(() -> {
                NaviDatabase.getInstance(ctx).clearOsintCache();
                ConnectorBus.clearRecentCache();
                NotificationBridgeService.clearRecentCache();
                NaviExecutors.postToMain(() -> Toast.makeText(ctx, R.string.NaviCacheCleared, Toast.LENGTH_SHORT).show());
            });
        });

        TextView panicBtn = actionBtn(ctx, R.string.NaviPanicWipe, Color.parseColor("#B91C1C"));
        panicBtn.setOnClickListener(v -> showPanicStep1(ctx));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(10);
        mCard.addView(panicBtn, plp);
        container.addView(mCard, marginBottom(dp(20)));
    }

    private String buildStatusLine(Context ctx, SecureConfigStore store, String healthJson, int pending, int events, int watch) {
        String bridgeState = lastBridgeOnline ? ctx.getString(R.string.NaviStatusOnline) : ctx.getString(R.string.NaviStatusOffline);
        String gemState = !store.getGeminiApiKeyCached().isEmpty() ? ctx.getString(R.string.NaviStatusConfigured) : ctx.getString(R.string.NaviStatusUnset);
        String orState = !store.getOpenRouterApiKeyCached().isEmpty() ? ctx.getString(R.string.NaviStatusConfigured) : ctx.getString(R.string.NaviStatusUnset);
        String primary = "?";
        String local = "?";
        if (healthJson != null && !healthJson.isEmpty()) {
            try {
                JsonElement el = JsonParser.parseString(healthJson);
                if (el.isJsonObject()) {
                    JsonObject obj = el.getAsJsonObject();
                    if (obj.has("primary")) primary = obj.get("primary").getAsString();
                    if (obj.has("local")) local = obj.get("local").getAsString();
                }
            } catch (Exception ignored) {
            }
        }
        return "Bridge: " + bridgeState
                + " • Profile: " + store.getConnectionProfile().getId().toUpperCase(Locale.US)
                + "\nPrimary: " + primary + " • Local: " + local
                + "\nGemini: " + gemState + " • OpenRouter: " + orState
                + "\nConnectors: " + (store.isNotificationBridgeEnabled() ? "ON" : "OFF")
                + " • pending_sync: " + pending
                + "\nEvents: " + events + " • Watchlist: " + watch;
    }

    private void showResponseCard(Context ctx, NaviBridgeResponse res) {
        if (cardOutputContainer == null) return;
        cardOutputContainer.removeAllViews();
        if (res.card != null) {
            cardOutputContainer.addView(NaviCardRenderer.renderCard(
                    ctx,
                    res.card,
                    NaviConfig.getBgColor(),
                    NaviConfig.getAccentColor(),
                    NaviConfig.getTextColor(),
                    NaviConfig.getSubTextColor(),
                    new NaviCardRenderer.ActionHandler() {
                        @Override
                        public void onCommand(String command) {
                            NaviCommandProcessor.execute(ctx, command, SCREEN_TAG, r2 -> showResponseCard(ctx, r2));
                        }

                        @Override
                        public void onDraft(String draftText) {
                            NaviUiHooks.insertDraftOrCopy(ctx, draftText);
                        }
                    }
            ));
        } else {
            TextView tv = new TextView(ctx);
            tv.setText(res.ok ? res.textReply : res.errorMessage);
            tv.setTextColor(res.ok ? NaviConfig.getTextColor() : Color.parseColor("#F87171"));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            cardOutputContainer.addView(tv);
        }
    }

    private void refreshFeedAsync(Context ctx) {
        NaviExecutors.DB_EXECUTOR.execute(() -> {
            List<NaviDatabase.UnifiedEventRecord> events =
                    NaviDatabase.getInstance(ctx).queryUnifiedEvents(selectedFeedSource, currentFeedQuery, 30);
            NaviExecutors.postToMain(() -> {
                if (feedListContainer == null) return;
                feedListContainer.removeAllViews();
                if (events.isEmpty()) {
                    TextView empty = new TextView(ctx);
                    empty.setText(R.string.NaviFeedEmpty);
                    empty.setTextColor(NaviConfig.getSubTextColor());
                    empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                    feedListContainer.addView(empty);
                    return;
                }
                for (NaviDatabase.UnifiedEventRecord ev : events) {
                    TextView item = new TextView(ctx);
                    String head = "[" + ev.source.toUpperCase(Locale.US) + "] " + (ev.title.isEmpty() ? ev.author : ev.title);
                    item.setText(head + "\n" + ev.text + (ev.url.isEmpty() ? "" : "\n" + ev.url));
                    item.setTextColor(NaviConfig.getTextColor());
                    item.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                    item.setPadding(dp(8), dp(8), dp(8), dp(8));
                    item.setBackground(roundRect(NaviConfig.getBgColor(), dp(10)));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    lp.bottomMargin = dp(6);
                    feedListContainer.addView(item, lp);
                }
            });
        });
    }

    private void promptBackupPassword(Context ctx, boolean export) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(4));

        EditText et = new EditText(ctx);
        et.setHint(R.string.NaviBackupPasswordHint);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(et);

        CheckBox includeCb = new CheckBox(ctx);
        includeCb.setText(R.string.NaviBackupIncludeTokens);
        includeCb.setChecked(false);
        if (export) {
            box.addView(includeCb);
        }

        new AlertDialog.Builder(ctx)
                .setTitle(R.string.NaviBackupPasswordTitle)
                .setView(box)
                .setPositiveButton(R.string.NaviProceed, (d, w) -> {
                    String p = et.getText().toString();
                    if (p.length() < PortableBackupManager.MIN_PASSWORD_LEN) {
                        Toast.makeText(ctx, R.string.NaviBackupPasswordHint, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    clearPendingPassword();
                    pendingBackupPassword = p.toCharArray();
                    pendingIncludeTokens = export && includeCb.isChecked();
                    Intent intent = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("application/octet-stream");
                    if (export) {
                        intent.putExtra(Intent.EXTRA_TITLE, "navigram_backup_" + System.currentTimeMillis() + ".navibak");
                    }
                    startActivityForResult(intent, export ? REQ_EXPORT_NAVIBAK : REQ_IMPORT_NAVIBAK);
                })
                .setNegativeButton(R.string.NaviCancel, null)
                .show();
    }

    private void showPanicStep1(Context ctx) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(8), dp(18), dp(4));

        TextView msg = new TextView(ctx);
        msg.setText(R.string.NaviPanicConfirmMsg1);
        box.addView(msg);

        CheckBox keepTg = new CheckBox(ctx);
        keepTg.setText(R.string.NaviPanicKeepTelegramSession);
        keepTg.setChecked(true);
        box.addView(keepTg);

        new AlertDialog.Builder(ctx)
                .setTitle(R.string.NaviPanicConfirmTitle1)
                .setView(box)
                .setPositiveButton(R.string.NaviProceed, (d, w) -> showPanicStep2(ctx, keepTg.isChecked()))
                .setNegativeButton(R.string.NaviCancel, null)
                .show();
    }

    private void showPanicStep2(Context ctx, boolean keepTelegramSession) {
        new AlertDialog.Builder(ctx)
                .setTitle(R.string.NaviPanicConfirmTitle2)
                .setMessage(R.string.NaviPanicConfirmMsg2)
                .setPositiveButton(R.string.NaviWipeConfirm, (d, w) -> executePanicWipe(ctx, keepTelegramSession))
                .setNegativeButton(R.string.NaviCancel, null)
                .show();
    }

    private interface TextCallback {
        void onAccept(String value);
    }

    private interface IntCallback {
        void onSelect(int index);
    }

    private interface BoolCallback {
        void onToggle(boolean value);
    }

    @android.annotation.SuppressLint("ApplySharedPref")
    private void executePanicWipe(Context ctx, boolean keepTelegramSession) {
        // Strict ordered shutdown: 1) cancel HTTP & background sync -> 2) close & delete DB -> 3) wipe prefs/caches/Keystore
        Context appCtx = ctx.getApplicationContext();
        NaviAgentClient.getInstance(appCtx).cancelAllCalls();
        NaviSyncManager.cancelAll(appCtx);
        ConnectorBus.clearRecentCache();
        NotificationBridgeService.clearRecentCache();
        NaviExecutors.DB_EXECUTOR.execute(() -> {
            NaviDatabase.getInstance(appCtx).closeAndDeleteDatabase(appCtx);
            SecureConfigStore.getInstance(appCtx).wipeAll();
            appCtx.getSharedPreferences(NaviConfig.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit();
            if (!keepTelegramSession) {
                try {
                    appCtx.getSharedPreferences("mainconfig", Context.MODE_PRIVATE).edit().clear().commit();
                } catch (Throwable ignored) {
                }
            }
            NaviExecutors.postToMain(() -> {
                Toast.makeText(appCtx, R.string.NaviPanicDone, Toast.LENGTH_LONG).show();
                if (getContext() != null) {
                    rebuild(getContext());
                }
            });
        });
    }

    private void clearPendingPassword() {
        if (pendingBackupPassword != null) {
            Arrays.fill(pendingBackupPassword, '\0');
            pendingBackupPassword = null;
        }
    }

    private void promptText(Context ctx, String title, String initial, TextCallback onSave) {
        EditText et = new EditText(ctx);
        et.setText(initial);
        new AlertDialog.Builder(ctx)
                .setTitle(title)
                .setView(et)
                .setPositiveButton(R.string.NaviSave, (d, w) -> onSave.onAccept(et.getText().toString().trim()))
                .setNegativeButton(R.string.NaviCancel, null)
                .show();
    }

    private void promptSecret(Context ctx, String title, String secretKey, Runnable after) {
        EditText et = new EditText(ctx);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(ctx)
                .setTitle(title)
                .setView(et)
                .setPositiveButton(R.string.NaviSave, (d, w) -> {
                    String val = et.getText().toString().trim();
                    NaviExecutors.IO_EXECUTOR.execute(() -> {
                        SecureConfigStore.getInstance(ctx).setSecretSync(secretKey, val);
                        NaviExecutors.postToMain(after);
                    });
                })
                .setNegativeButton(R.string.NaviCancel, null)
                .show();
    }

    private void addSectionHeader(Context ctx, int resId, int accent) {
        TextView tv = new TextView(ctx);
        tv.setText(resId);
        tv.setTextColor(accent);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(4), dp(4), dp(4), dp(6));
        container.addView(tv);
    }

    private LinearLayout createCard(Context ctx, int color) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(color, dp(16)));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        return card;
    }

    private void addChoicePillRow(Context ctx, LinearLayout parent, String[] labels, int selectedIdx,
                                  int accent, IntCallback onSelect) {
        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView pill = new TextView(ctx);
            pill.setText(labels[i]);
            pill.setTextColor(Color.WHITE);
            pill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            pill.setTypeface(Typeface.DEFAULT_BOLD);
            pill.setPadding(dp(12), dp(7), dp(12), dp(7));
            pill.setBackground(roundRect(i == selectedIdx ? accent : Color.parseColor("#334155"), dp(12)));
            pill.setOnClickListener(v -> onSelect.onSelect(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            row.addView(pill, lp);
        }
        hsv.addView(row);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(8);
        parent.addView(hsv, hlp);
    }

    private void addRow(Context ctx, LinearLayout parent, String title, String subtitle,
                        int textColor, int subColor, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(2), dp(7), dp(2), dp(7));
        row.setOnClickListener(click);
        TextView t1 = new TextView(ctx);
        t1.setText(title);
        t1.setTextColor(textColor);
        t1.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        row.addView(t1);
        TextView t2 = new TextView(ctx);
        t2.setText(subtitle);
        t2.setTextColor(subColor);
        t2.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        row.addView(t2);
        parent.addView(row);
    }

    private void addToggle(Context ctx, LinearLayout parent, String title, boolean checked,
                           int textColor, int accent, BoolCallback onToggle) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(7), dp(2), dp(7));
        TextView t1 = new TextView(ctx);
        t1.setText(title);
        t1.setTextColor(textColor);
        t1.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        row.addView(t1, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView badge = new TextView(ctx);
        badge.setText(checked ? R.string.NaviOn : R.string.NaviOff);
        badge.setTextColor(Color.WHITE);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        badge.setBackground(roundRect(checked ? accent : Color.parseColor("#334155"), dp(10)));
        row.addView(badge);
        row.setOnClickListener(v -> onToggle.onToggle(!checked));
        parent.addView(row);
    }

    private TextView actionBtn(Context ctx, int resId, int color) {
        TextView tv = new TextView(ctx);
        tv.setText(resId);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(10), dp(9), dp(10), dp(9));
        tv.setBackground(roundRect(color, dp(10)));
        return tv;
    }

    @android.annotation.TargetApi(30)
    private static int extractBottomInsetApi30(WindowInsets insets) {
        return insets.getInsets(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime()
        ).bottom;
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
