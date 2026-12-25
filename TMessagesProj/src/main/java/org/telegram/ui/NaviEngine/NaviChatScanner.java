package org.telegram.ui.NaviEngine;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.browser.Browser;
import org.telegram.ui.ActionBar.BottomSheet;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class NaviChatScanner extends BottomSheet {

    private static final Pattern LINK_PATTERN = Pattern.compile("https?://[A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-]+");
    private static final Pattern PHONE_PATTERN = Pattern.compile("(?<!\\d)\\+?\\d[\\d\\s()\\-]{8,16}\\d(?!\\d)");
    private static final Pattern USERNAME_PATTERN = Pattern.compile("(?<![A-Za-z0-9._%+-])@[A-Za-z][A-Za-z0-9_]{3,31}");
    private static final Pattern IPV4_PATTERN = Pattern.compile("\\b(?:(?:25[0-5]|2[0-4]\\d|[01]?\\d\\d?)\\.){3}(?:25[0-5]|2[0-4]\\d|[01]?\\d\\d?)\\b");
    private static final Pattern COORD_PATTERN = Pattern.compile("(?<!\\d)-?(?:[1-8]?\\d(?:\\.\\d{4,8})|90(?:\\.0{4,8})),\\s*-?(?:1[0-7]\\d(?:\\.\\d{4,8})|[1-9]?\\d(?:\\.\\d{4,8})|180(?:\\.0{4,8}))(?!\\d)");

    public static final class ScanResult {
        public final List<String> links;
        public final List<String> phones;
        public final List<String> usernames;
        public final List<String> ipsAndCoords;

        public ScanResult(List<String> links, List<String> phones, List<String> usernames, List<String> ipsAndCoords) {
            this.links = links;
            this.phones = phones;
            this.usernames = usernames;
            this.ipsAndCoords = ipsAndCoords;
        }
    }

    public static ScanResult scanTexts(List<String> texts) {
        Set<String> links = new LinkedHashSet<>();
        Set<String> phones = new LinkedHashSet<>();
        Set<String> usernames = new LinkedHashSet<>();
        Set<String> ipCoords = new LinkedHashSet<>();

        if (texts != null) {
            for (String raw : texts) {
                if (raw == null || raw.isEmpty()) continue;

                Matcher mLink = LINK_PATTERN.matcher(raw);
                while (mLink.find()) {
                    String url = mLink.group();
                    while (url.endsWith(".") || url.endsWith(",") || url.endsWith(")")) {
                        url = url.substring(0, url.length() - 1);
                    }
                    links.add(url);
                }

                Matcher mUser = USERNAME_PATTERN.matcher(raw);
                while (mUser.find()) {
                    usernames.add(mUser.group());
                }

                Matcher mIp = IPV4_PATTERN.matcher(raw);
                while (mIp.find()) {
                    ipCoords.add("IP: " + mIp.group());
                }

                Matcher mCoord = COORD_PATTERN.matcher(raw);
                while (mCoord.find()) {
                    ipCoords.add("GPS: " + mCoord.group());
                }

                Matcher mPhone = PHONE_PATTERN.matcher(raw);
                while (mPhone.find()) {
                    String candidate = mPhone.group().trim();
                    String digitsOnly = candidate.replaceAll("\\D", "");
                    if (digitsOnly.length() >= 10 && digitsOnly.length() <= 15) {
                        phones.add(candidate);
                    }
                }
            }
        }

        return new ScanResult(
                new ArrayList<>(links),
                new ArrayList<>(phones),
                new ArrayList<>(usernames),
                new ArrayList<>(ipCoords)
        );
    }

    private final Context ctx;
    private final ScanResult scanResult;
    private int currentTab = 0;
    private final TextView[] tabButtons = new TextView[4];
    private LinearLayout listContainer;

    public NaviChatScanner(Context context, List<String> messageTexts) {
        super(context, false);
        this.ctx = context;
        this.scanResult = scanTexts(messageTexts);
        setApplyBottomPadding(false);
        buildUi();
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(roundRect(NaviConfig.getBgColor(), dp(20)));
        root.setPadding(dp(16), dp(16), dp(16), dp(20));

        TextView title = new TextView(ctx);
        title.setText("Сканер чата (NaviEngine)");
        title.setTextColor(NaviConfig.getTextColor());
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        LinearLayout tabsRow = new LinearLayout(ctx);
        tabsRow.setOrientation(LinearLayout.HORIZONTAL);
        tabsRow.setPadding(0, dp(12), 0, dp(10));

        String[] titles = new String[]{
                "Ссылки (" + scanResult.links.size() + ")",
                "Телефоны (" + scanResult.phones.size() + ")",
                "@Юзеры (" + scanResult.usernames.size() + ")",
                "IP / GPS (" + scanResult.ipsAndCoords.size() + ")"
        };

        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView tab = new TextView(ctx);
            tab.setText(titles[i]);
            tab.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
            tab.setTypeface(Typeface.DEFAULT_BOLD);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(dp(6), dp(8), dp(6), dp(8));
            tab.setOnClickListener(v -> selectTab(idx));
            tabButtons[i] = tab;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 3) lp.rightMargin = dp(4);
            tabsRow.addView(tab, lp);
        }
        root.addView(tabsRow);

        ScrollView scroll = new ScrollView(ctx);
        listContainer = new LinearLayout(ctx);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(300)));

        TextView copyAllBtn = new TextView(ctx);
        copyAllBtn.setText("Копировать текущую вкладку");
        copyAllBtn.setTextColor(Color.WHITE);
        copyAllBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        copyAllBtn.setTypeface(Typeface.DEFAULT_BOLD);
        copyAllBtn.setGravity(Gravity.CENTER);
        copyAllBtn.setPadding(dp(12), dp(12), dp(12), dp(12));
        copyAllBtn.setBackground(roundRect(NaviConfig.getAccentColor(), dp(14)));
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = dp(12);
        copyAllBtn.setOnClickListener(v -> copyCurrentTab());
        root.addView(copyAllBtn, btnLp);

        setCustomView(root);
        selectTab(0);
    }

    private List<String> getTabItems(int tab) {
        switch (tab) {
            case 1:
                return scanResult.phones;
            case 2:
                return scanResult.usernames;
            case 3:
                return scanResult.ipsAndCoords;
            case 0:
            default:
                return scanResult.links;
        }
    }

    private void selectTab(int idx) {
        currentTab = idx;
        for (int i = 0; i < 4; i++) {
            boolean active = (i == idx);
            tabButtons[i].setTextColor(active ? Color.WHITE : NaviConfig.getSubTextColor());
            tabButtons[i].setBackground(roundRect(active ? NaviConfig.getAccentColor() : NaviConfig.getCardColor(), dp(10)));
        }

        listContainer.removeAllViews();
        List<String> items = getTabItems(idx);
        if (items.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText("В загруженных сообщениях ничего не найдено");
            empty.setTextColor(NaviConfig.getSubTextColor());
            empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(12), dp(32), dp(12), dp(32));
            listContainer.addView(empty);
            return;
        }

        for (String val : items) {
            TextView itemTv = new TextView(ctx);
            itemTv.setText(val);
            itemTv.setTextColor(idx == 0 ? NaviConfig.getAccentColor() : NaviConfig.getTextColor());
            itemTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            itemTv.setBackground(roundRect(NaviConfig.getCardColor(), dp(12)));
            itemTv.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(6);
            itemTv.setOnClickListener(v -> {
                AndroidUtilities.addToClipboard(val);
                Toast.makeText(ctx, "Скопировано: " + val, Toast.LENGTH_SHORT).show();
                if (idx == 0 && (val.startsWith("http://") || val.startsWith("https://"))) {
                    Browser.openUrl(ctx, val);
                }
            });
            listContainer.addView(itemTv, lp);
        }
    }

    private void copyCurrentTab() {
        List<String> items = getTabItems(currentTab);
        if (items.isEmpty()) {
            Toast.makeText(ctx, "Список пуст", Toast.LENGTH_SHORT).show();
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(items.get(i));
        }
        AndroidUtilities.addToClipboard(sb.toString());
        Toast.makeText(ctx, "Скопировано элементов: " + items.size(), Toast.LENGTH_SHORT).show();
    }

    private static GradientDrawable roundRect(int color, int radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(radiusPx);
        gd.setColor(color);
        return gd;
    }

    private static int dp(float v) {
        return AndroidUtilities.dp(v);
    }
}
