package org.telegram.ui.NaviEngine;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.browser.Browser;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BottomSheet;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;

public final class NaviOsintSheet extends BottomSheet {

    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{2,64}$");
    private static final int TIMEOUT_MS = 6000;
    private static final String MOBILE_UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36";

    private static final ExecutorService SCAN_EXECUTOR = Executors.newFixedThreadPool(4);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private final Context ctx;
    private final TLRPC.User targetUser;
    private EditText usernameInput;
    private TextView statusLabel;
    private LinearLayout resultsContainer;
    private TextView aiSummaryView;
    private String lastReportText = "";
    private volatile boolean scanning = false;

    public static final class ProbeHit {
        public final String service;
        public final String url;
        public final boolean found;
        public final String details;

        public ProbeHit(String service, String url, boolean found, String details) {
            this.service = service;
            this.url = url;
            this.found = found;
            this.details = details;
        }
    }

    public NaviOsintSheet(Context context, TLRPC.User user) {
        super(context, true);
        this.ctx = context;
        this.targetUser = user;
        setApplyBottomPadding(false);
        buildUi();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(roundRect(NaviConfig.getBgColor(), dp(20)));
        root.setPadding(dp(16), dp(16), dp(16), dp(20));

        TextView title = new TextView(ctx);
        title.setText("OSINT / Досье (NaviEngine v4.0)");
        title.setTextColor(NaviConfig.getTextColor());
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(ctx);
        sub.setText("Автономный онлайн-сканер публичных профилей без ПК и серверов");
        sub.setTextColor(NaviConfig.getSubTextColor());
        sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        sub.setPadding(0, dp(4), 0, dp(12));
        root.addView(sub);

        if (targetUser != null) {
            LinearLayout dossierCard = createCard();
            TextView userHeader = new TextView(ctx);
            String uname = UserObject.getPublicUsername(targetUser);
            String fullName = ((targetUser.first_name != null ? targetUser.first_name : "") + " " + (targetUser.last_name != null ? targetUser.last_name : "")).trim();
            userHeader.setText("ID: " + targetUser.id + " • " + (fullName.isEmpty() ? "Без имени" : fullName)
                    + (uname != null && !uname.isEmpty() ? " (@" + uname + ")" : ""));
            userHeader.setTextColor(NaviConfig.getTextColor());
            userHeader.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            userHeader.setTypeface(Typeface.DEFAULT_BOLD);
            dossierCard.addView(userHeader);

            List<String> history = NaviDatabase.getInstance().getProfileHistory(targetUser.id, 5);
            TextView histTv = new TextView(ctx);
            histTv.setTextColor(NaviConfig.getSubTextColor());
            histTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            histTv.setPadding(0, dp(4), 0, dp(8));
            if (history.isEmpty()) {
                histTv.setText("История изменений профиля: пока нет записей");
            } else {
                StringBuilder sb = new StringBuilder("История профиля:\n");
                for (String h : history) {
                    sb.append("• ").append(h).append("\n");
                }
                histTv.setText(sb.toString().trim());
            }
            dossierCard.addView(histTv);

            boolean watched = NaviDatabase.getInstance().isInWatchlist(targetUser.id);
            TextView watchBtn = createButton(watched ? "★ В Радаре (Watchlist активен)" : "☆ Добавить в Радар (Watchlist)",
                    watched ? Color.parseColor("#2E7D32") : NaviConfig.getAccentColor());
            watchBtn.setOnClickListener(v -> {
                String u = UserObject.getPublicUsername(targetUser);
                boolean now = NaviDatabase.getInstance().toggleWatchlist(targetUser.id, u, fullName);
                watchBtn.setText(now ? "★ В Радаре (Watchlist активен)" : "☆ Добавить в Радар (Watchlist)");
                watchBtn.setBackground(roundRect(now ? Color.parseColor("#2E7D32") : NaviConfig.getAccentColor(), dp(12)));
            });
            dossierCard.addView(watchBtn);
            root.addView(dossierCard, marginParams(0, 0, 0, dp(10)));
        }

        LinearLayout inputCard = createCard();
        usernameInput = new EditText(ctx);
        usernameInput.setHint("Введите username (без @)");
        usernameInput.setHintTextColor(NaviConfig.getSubTextColor());
        usernameInput.setTextColor(NaviConfig.getTextColor());
        usernameInput.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        usernameInput.setSingleLine(true);
        usernameInput.setBackground(roundRect(Color.parseColor("#101722"), dp(12)));
        usernameInput.setPadding(dp(12), dp(10), dp(12), dp(10));

        String initialUsername = "";
        if (targetUser != null) {
            String u = UserObject.getPublicUsername(targetUser);
            if (u != null && !u.isEmpty()) {
                initialUsername = u;
            } else if (targetUser.username != null) {
                initialUsername = targetUser.username;
            }
        }
        usernameInput.setText(initialUsername);
        inputCard.addView(usernameInput);

        LinearLayout btnRow1 = new LinearLayout(ctx);
        btnRow1.setOrientation(LinearLayout.HORIZONTAL);
        btnRow1.setPadding(0, dp(8), 0, 0);

        TextView scanBtn = createButton("OSINT / Досье", NaviConfig.getAccentColor());
        scanBtn.setOnClickListener(v -> startOnlineScan(false));
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = dp(6);
        btnRow1.addView(scanBtn, lp1);

        TextView refreshBtn = createButton("Обновить", Color.parseColor("#263245"));
        refreshBtn.setOnClickListener(v -> startOnlineScan(true));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.7f);
        lp2.rightMargin = dp(6);
        btnRow1.addView(refreshBtn, lp2);

        TextView copyBtn = createButton("Копировать отчёт", Color.parseColor("#263245"));
        copyBtn.setOnClickListener(v -> {
            if (lastReportText == null || lastReportText.isEmpty()) {
                Toast.makeText(ctx, "Сначала выполните проверку", Toast.LENGTH_SHORT).show();
                return;
            }
            AndroidUtilities.addToClipboard(lastReportText);
            Toast.makeText(ctx, "OSINT-отчёт скопирован", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        btnRow1.addView(copyBtn, lp3);

        inputCard.addView(btnRow1);

        LinearLayout btnRow2 = new LinearLayout(ctx);
        btnRow2.setOrientation(LinearLayout.HORIZONTAL);
        btnRow2.setPadding(0, dp(6), 0, 0);
        boolean hasRow2 = false;

        if (!NaviConfig.getBridgeUrl().isEmpty()) {
            hasRow2 = true;
            TextView sherlockBtn = createButton("Глубокий скан (Sherlock)", Color.parseColor("#5E35B1"));
            sherlockBtn.setOnClickListener(v -> runBridgeSherlockScan());
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            slp.rightMargin = dp(6);
            btnRow2.addView(sherlockBtn, slp);
        }

        if (NaviConfig.hasCloudAiKey() || !NaviConfig.getBridgeUrl().isEmpty()) {
            hasRow2 = true;
            TextView aiBtn = createButton("ИИ-резюме по найденному", Color.parseColor("#00897B"));
            aiBtn.setOnClickListener(v -> runAiSummary());
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            btnRow2.addView(aiBtn, alp);
        }

        if (hasRow2) {
            inputCard.addView(btnRow2);
        }

        root.addView(inputCard, marginParams(0, 0, 0, dp(10)));

        statusLabel = new TextView(ctx);
        statusLabel.setTextColor(NaviConfig.getSubTextColor());
        statusLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        statusLabel.setPadding(dp(4), 0, dp(4), dp(8));
        statusLabel.setText("Готов к проверке");
        root.addView(statusLabel);

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout scrollInner = new LinearLayout(ctx);
        scrollInner.setOrientation(LinearLayout.VERTICAL);

        aiSummaryView = new TextView(ctx);
        aiSummaryView.setTextColor(NaviConfig.getTextColor());
        aiSummaryView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        aiSummaryView.setBackground(roundRect(NaviConfig.getCardColor(), dp(14)));
        aiSummaryView.setPadding(dp(12), dp(10), dp(12), dp(10));
        aiSummaryView.setVisibility(View.GONE);
        scrollInner.addView(aiSummaryView, marginParams(0, 0, 0, dp(8)));

        resultsContainer = new LinearLayout(ctx);
        resultsContainer.setOrientation(LinearLayout.VERTICAL);
        scrollInner.addView(resultsContainer);
        scroll.addView(scrollInner);

        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(320));
        root.addView(scroll, scrollLp);

        setCustomView(root);

        if (!initialUsername.isEmpty()) {
            loadCachedIfPresent(cleanUsername(initialUsername));
        }
    }

    private String cleanUsername(String raw) {
        if (raw == null) return "";
        String u = raw.trim();
        while (u.startsWith("@")) {
            u = u.substring(1).trim();
        }
        return u;
    }

    private void loadCachedIfPresent(String username) {
        if (!USERNAME_PATTERN.matcher(username).matches()) return;
        NaviDatabase.OsintCacheEntry entry = NaviDatabase.getInstance().getOsintCache(username);
        if (entry != null) {
            long ageMin = Math.max(0L, (System.currentTimeMillis() - entry.ts) / 60000L);
            String ageStr = ageMin < 60 ? (ageMin + " мин. назад") : ((ageMin / 60) + " ч. назад");
            statusLabel.setText("Кеш для @" + username + " (проверено " + ageStr + (entry.isFresh() ? ")" : ", устарел)"));
            renderFromJson(username, entry.resultJson);
        }
    }

    private void startOnlineScan(boolean forceRefresh) {
        if (scanning) {
            Toast.makeText(ctx, "Сканирование уже выполняется...", Toast.LENGTH_SHORT).show();
            return;
        }
        final String u = cleanUsername(usernameInput.getText() != null ? usernameInput.getText().toString() : "");
        if (!USERNAME_PATTERN.matcher(u).matches()) {
            Toast.makeText(ctx, "Некорректный username (2–64 символа A-Z, 0-9, . _ -)", Toast.LENGTH_SHORT).show();
            return;
        }

        if (!forceRefresh) {
            NaviDatabase.OsintCacheEntry cached = NaviDatabase.getInstance().getOsintCache(u);
            if (cached != null && cached.isFresh()) {
                loadCachedIfPresent(u);
                return;
            }
        }

        scanning = true;
        statusLabel.setText("Онлайн-проверка @" + u + " по 9 площадкам...");
        resultsContainer.removeAllViews();

        Thread coordinator = new Thread(() -> {
            try {
                List<Callable<ProbeHit>> tasks = buildProbes(u);
                List<Future<ProbeHit>> futures = SCAN_EXECUTOR.invokeAll(tasks);
                List<ProbeHit> hits = new ArrayList<>();
                for (Future<ProbeHit> f : futures) {
                    try {
                        ProbeHit h = f.get();
                        if (h != null) hits.add(h);
                    } catch (Exception ignored) {
                    }
                }

                JSONArray arr = new JSONArray();
                for (ProbeHit h : hits) {
                    JSONObject o = new JSONObject();
                    o.put("service", h.service);
                    o.put("url", h.url);
                    o.put("found", h.found);
                    o.put("details", h.details == null ? "" : h.details);
                    arr.put(o);
                }
                JSONObject rootJson = new JSONObject();
                rootJson.put("username", u);
                rootJson.put("ts", System.currentTimeMillis());
                rootJson.put("items", arr);
                String jsonStr = rootJson.toString();

                NaviDatabase.getInstance().putOsintCache(u, jsonStr);

                MAIN_HANDLER.post(() -> {
                    scanning = false;
                    statusLabel.setText("Онлайн-проверка @" + u + " завершена только что");
                    renderFromJson(u, jsonStr);
                });
            } catch (Exception e) {
                MAIN_HANDLER.post(() -> {
                    scanning = false;
                    statusLabel.setText("Ошибка сканирования: " + (e.getMessage() != null ? e.getMessage() : "неизвестно"));
                });
            }
        });
        coordinator.start();
    }

    private void runBridgeSherlockScan() {
        final String u = cleanUsername(usernameInput.getText() != null ? usernameInput.getText().toString() : "");
        if (!USERNAME_PATTERN.matcher(u).matches()) {
            Toast.makeText(ctx, "Введите корректный username", Toast.LENGTH_SHORT).show();
            return;
        }
        final String bridge = NaviConfig.getBridgeUrl();
        if (bridge.isEmpty()) return;
        statusLabel.setText("Запрос Sherlock через локальный мост для @" + u + "...");
        SCAN_EXECUTOR.execute(() -> {
            HttpURLConnection conn = null;
            try {
                String url = bridge + "/osint/sherlock?username=" + URLEncoder.encode(u, "UTF-8");
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(TIMEOUT_MS);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("User-Agent", MOBILE_UA);
                int code = conn.getResponseCode();
                String body = readBody(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream(), 32000);
                MAIN_HANDLER.post(() -> {
                    aiSummaryView.setVisibility(View.VISIBLE);
                    aiSummaryView.setText("Sherlock Bridge (" + code + "):\n" + body);
                    statusLabel.setText("Глубокий скан Sherlock завершён");
                });
            } catch (Exception e) {
                MAIN_HANDLER.post(() -> statusLabel.setText("Мост Sherlock недоступен: " + e.getMessage()));
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private void runAiSummary() {
        if (lastReportText == null || lastReportText.trim().isEmpty()) {
            Toast.makeText(ctx, "Сначала запустите OSINT-проверку", Toast.LENGTH_SHORT).show();
            return;
        }
        aiSummaryView.setVisibility(View.VISIBLE);
        aiSummaryView.setText("Генерация ИИ-резюме по найденным профилям...");
        String prompt = "Составь краткое аналитическое OSINT-резюме на русском языке по результатам проверки публичных профилей:\n\n" + lastReportText;
        NaviAiClient.chat(prompt, new NaviAiClient.Callback() {
            @Override
            public void onSuccess(String text) {
                aiSummaryView.setVisibility(View.VISIBLE);
                aiSummaryView.setText("ИИ-резюме:\n" + text);
            }

            @Override
            public void onError(String message) {
                aiSummaryView.setVisibility(View.VISIBLE);
                aiSummaryView.setText("Ошибка ИИ: " + message);
            }
        });
    }

    private void renderFromJson(String username, String jsonStr) {
        resultsContainer.removeAllViews();
        StringBuilder report = new StringBuilder();
        report.append("NaviGram OSINT Report for @").append(username).append("\n");

        int foundCount = 0;
        try {
            JSONObject obj = new JSONObject(jsonStr);
            JSONArray items = obj.optJSONArray("items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i);
                    if (item == null) continue;
                    String service = item.optString("service", "");
                    String url = item.optString("url", "");
                    boolean found = item.optBoolean("found", false);
                    String details = item.optString("details", "");

                    if (found) {
                        foundCount++;
                        report.append("[+] ").append(service).append(": ").append(url);
                        if (!details.isEmpty()) report.append(" (").append(details).append(")");
                        report.append("\n");
                    }

                    LinearLayout row = createCard();
                    row.setPadding(dp(12), dp(10), dp(12), dp(10));

                    TextView line1 = new TextView(ctx);
                    line1.setText((found ? "🟢 " : "⚪ ") + service + (found ? " — НАЙДЕН" : " — не найден"));
                    line1.setTextColor(found ? NaviConfig.getTextColor() : NaviConfig.getSubTextColor());
                    line1.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
                    line1.setTypeface(found ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                    row.addView(line1);

                    if (found) {
                        if (!details.isEmpty()) {
                            TextView det = new TextView(ctx);
                            det.setText(details);
                            det.setTextColor(NaviConfig.getSubTextColor());
                            det.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                            det.setPadding(0, dp(2), 0, 0);
                            row.addView(det);
                        }
                        TextView linkTv = new TextView(ctx);
                        linkTv.setText(url);
                        linkTv.setTextColor(NaviConfig.getAccentColor());
                        linkTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                        linkTv.setPadding(0, dp(4), 0, 0);
                        row.addView(linkTv);
                        final String clickUrl = url;
                        row.setOnClickListener(v -> Browser.openUrl(ctx, clickUrl));
                    }

                    resultsContainer.addView(row, marginParams(0, 0, 0, dp(6)));
                }
            }
        } catch (Exception ignored) {
        }
        report.append("Итого совпадений: ").append(foundCount);
        lastReportText = report.toString();
    }

    private List<Callable<ProbeHit>> buildProbes(String u) {
        List<Callable<ProbeHit>> list = new ArrayList<>();
        // 1. GitHub JSON API
        list.add(() -> {
            String api = "https://api.github.com/users/" + u;
            String web = "https://github.com/" + u;
            HttpResult r = httpGet(api, true);
            if (r.code == 200 && !r.body.isEmpty()) {
                JSONObject j = new JSONObject(r.body);
                if (j.has("login")) {
                    String name = j.optString("name", "");
                    int repos = j.optInt("public_repos", 0);
                    String bio = j.optString("bio", "");
                    String info = ("Репозиториев: " + repos
                            + (name != null && !name.isEmpty() && !"null".equals(name) ? " • " + name : "")
                            + (bio != null && !bio.isEmpty() && !"null".equals(bio) ? " • " + bio : "")).trim();
                    return new ProbeHit("GitHub", web, true, info);
                }
            }
            return new ProbeHit("GitHub", web, false, "");
        });
        // 2. GitLab JSON API
        list.add(() -> {
            String api = "https://gitlab.com/api/v4/users?username=" + URLEncoder.encode(u, "UTF-8");
            String web = "https://gitlab.com/" + u;
            HttpResult r = httpGet(api, true);
            if (r.code == 200 && r.body.trim().startsWith("[")) {
                JSONArray arr = new JSONArray(r.body);
                if (arr.length() > 0) {
                    JSONObject first = arr.getJSONObject(0);
                    String name = first.optString("name", "");
                    String state = first.optString("state", "");
                    return new ProbeHit("GitLab", first.optString("web_url", web), true, name + (!state.isEmpty() ? " (" + state + ")" : ""));
                }
            }
            return new ProbeHit("GitLab", web, false, "");
        });
        // 3. Reddit JSON API
        list.add(() -> {
            String api = "https://www.reddit.com/user/" + u + "/about.json";
            String web = "https://www.reddit.com/user/" + u;
            HttpResult r = httpGet(api, true);
            if (r.code == 200 && r.body.contains("\"data\"")) {
                JSONObject j = new JSONObject(r.body);
                JSONObject data = j.optJSONObject("data");
                if (data != null && data.has("name") && !data.optBoolean("is_suspended", false)) {
                    int karma = data.optInt("total_karma", 0);
                    return new ProbeHit("Reddit", web, true, "Карма: " + karma);
                }
            }
            return new ProbeHit("Reddit", web, false, "");
        });
        // 4. Telegram public t.me
        list.add(() -> {
            String web = "https://t.me/" + u;
            HttpResult r = httpGet(web, false);
            boolean ok = r.code == 200 && r.body.contains("tgme_page_title") && !r.body.contains("tgme_page_icon_user");
            if (r.code == 200 && r.body.contains("tgme_page_title")) {
                ok = true;
            }
            return new ProbeHit("Telegram (t.me)", web, ok, ok ? "Публичная страница активна" : "");
        });
        // 5. Habr
        list.add(() -> checkHtmlSite("Habr", "https://habr.com/ru/users/" + u + "/",
                new String[]{"page-error", "Страница не найдена", "404"}));
        // 6. Steam
        list.add(() -> checkHtmlSite("Steam", "https://steamcommunity.com/id/" + u,
                new String[]{"The specified profile could not be found", "Указанный профиль не найден", "Error"}));
        // 7. Keybase
        list.add(() -> checkHtmlSite("Keybase", "https://keybase.io/" + u,
                new String[]{"404", "Not Found", "not a Keybase user"}));
        // 8. Medium
        list.add(() -> checkHtmlSite("Medium", "https://medium.com/@" + u,
                new String[]{"PAGE NOT FOUND", "Out of nothing, something"}));
        // 9. Pinterest
        list.add(() -> checkHtmlSite("Pinterest", "https://www.pinterest.com/" + u + "/",
                new String[]{"User not found", "Sorry! We couldn't find that page"}));
        return list;
    }

    private ProbeHit checkHtmlSite(String name, String url, String[] soft404Markers) {
        HttpResult r = httpGet(url, false);
        if (r.code == 200 && r.body != null && r.body.length() > 200) {
            String lower = r.body.toLowerCase(Locale.US);
            for (String m : soft404Markers) {
                if (lower.contains(m.toLowerCase(Locale.US))) {
                    return new ProbeHit(name, url, false, "");
                }
            }
            return new ProbeHit(name, url, true, "HTTP 200 OK");
        }
        return new ProbeHit(name, url, false, "");
    }

    private static final class HttpResult {
        final int code;
        final String body;

        HttpResult(int code, String body) {
            this.code = code;
            this.body = body == null ? "" : body;
        }
    }

    private static HttpResult httpGet(String urlStr, boolean acceptJson) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", MOBILE_UA);
            conn.setRequestProperty("Accept", acceptJson ? "application/json" : "text/html,application/xhtml+xml");
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String text = readBody(is, 16384);
            return new HttpResult(code, text);
        } catch (Exception e) {
            return new HttpResult(-1, "");
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readBody(InputStream is, int maxChars) {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            char[] buf = new char[2048];
            int n;
            while ((n = br.read(buf)) > 0) {
                sb.append(buf, 0, n);
                if (sb.length() >= maxChars) break;
            }
        } catch (Exception ignored) {
        }
        return sb.toString();
    }

    private LinearLayout createCard() {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(NaviConfig.getCardColor(), dp(16)));
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        return card;
    }

    private TextView createButton(String text, int bgColor) {
        TextView btn = new TextView(ctx);
        btn.setText(text);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(10), dp(10), dp(10), dp(10));
        btn.setBackground(roundRect(bgColor, dp(12)));
        return btn;
    }

    private static GradientDrawable roundRect(int color, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(radiusPx);
        gd.setColor(color);
        return gd;
    }

    private static LinearLayout.LayoutParams marginParams(int l, int t, int r, int b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(l, t, r, b);
        return lp;
    }

    private static int dp(float v) {
        return AndroidUtilities.dp(v);
    }
}
