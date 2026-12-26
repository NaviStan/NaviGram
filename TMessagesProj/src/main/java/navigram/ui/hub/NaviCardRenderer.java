package navigram.ui.hub;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.messenger.browser.Browser;

import navigram.bridge.NaviCardModels.NaviAction;
import navigram.bridge.NaviCardModels.NaviCard;
import navigram.security.LinkSanitizer;

/**
 * Universal renderer for Server-Driven UI (SDUI) schema "1" cards
 * (NaviScan, Hive/Matka, Dominator/Replicants, Navi-Recon, Navi Shield).
 */
public final class NaviCardRenderer {

    public interface ActionHandler {
        void onCommand(String command);
        void onDraft(String draftText);
    }

    private NaviCardRenderer() {
    }

    public static View renderCard(Context ctx, NaviCard card, int cardColor, int accentColor,
                                  int textColor, int subTextColor, ActionHandler handler) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(roundRect(cardColor, dp(14)));
        root.setPadding(dp(14), dp(12), dp(14), dp(12));

        if (card.title != null && !card.title.isEmpty()) {
            TextView titleTv = new TextView(ctx);
            titleTv.setText(card.title);
            titleTv.setTextColor(textColor);
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            titleTv.setTypeface(Typeface.DEFAULT_BOLD);
            root.addView(titleTv);
        }

        if (!card.badges.isEmpty()) {
            HorizontalScrollView hsv = new HorizontalScrollView(ctx);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout badgeRow = new LinearLayout(ctx);
            badgeRow.setOrientation(LinearLayout.HORIZONTAL);
            badgeRow.setPadding(0, dp(6), 0, dp(4));
            for (String b : card.badges) {
                TextView pill = new TextView(ctx);
                pill.setText(b);
                pill.setTextColor(accentColor);
                pill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10);
                pill.setTypeface(Typeface.DEFAULT_BOLD);
                pill.setPadding(dp(8), dp(3), dp(8), dp(3));
                pill.setBackground(roundRect(Color.argb(40, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)), dp(8)));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.rightMargin = dp(6);
                badgeRow.addView(pill, lp);
            }
            hsv.addView(badgeRow);
            root.addView(hsv);
        }

        if (card.summary != null && !card.summary.isEmpty()) {
            TextView sumTv = new TextView(ctx);
            sumTv.setText(card.summary);
            sumTv.setTextColor(subTextColor);
            sumTv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
            sumTv.setPadding(0, dp(4), 0, dp(8));
            sumTv.setTextIsSelectable(true);
            root.addView(sumTv);
        }

        if (!card.actions.isEmpty()) {
            HorizontalScrollView hsv = new HorizontalScrollView(ctx);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (NaviAction action : card.actions) {
                TextView btn = new TextView(ctx);
                btn.setText(action.label);
                btn.setTextColor(Color.WHITE);
                btn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
                btn.setTypeface(Typeface.DEFAULT_BOLD);
                btn.setGravity(Gravity.CENTER);
                btn.setPadding(dp(12), dp(7), dp(12), dp(7));
                btn.setBackground(roundRect(accentColor, dp(10)));
                btn.setOnClickListener(v -> handleAction(ctx, action, handler));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.rightMargin = dp(8);
                row.addView(btn, lp);
            }
            hsv.addView(row);
            root.addView(hsv);
        }
        return root;
    }

    private static void handleAction(Context ctx, NaviAction action, ActionHandler handler) {
        if (action == null) return;
        switch (action.type) {
            case "command":
                if (handler != null) {
                    handler.onCommand(action.payload);
                }
                break;
            case "copy":
                AndroidUtilities.addToClipboard(action.payload);
                Toast.makeText(ctx, R.string.NaviCopied, Toast.LENGTH_SHORT).show();
                break;
            case "draft":
                if (handler != null) {
                    handler.onDraft(action.payload);
                } else {
                    AndroidUtilities.addToClipboard(action.payload);
                    Toast.makeText(ctx, R.string.NaviCopied, Toast.LENGTH_SHORT).show();
                }
                break;
            case "url":
                if (!LinkSanitizer.isAllowedActionUrl(action.payload)) {
                    Toast.makeText(ctx, R.string.NaviActionBlockedUrl, Toast.LENGTH_SHORT).show();
                    return;
                }
                String clean = LinkSanitizer.sanitize(action.payload);
                if (clean != null) {
                    Browser.openUrl(ctx, clean);
                } else {
                    Toast.makeText(ctx, R.string.NaviActionBlockedUrl, Toast.LENGTH_SHORT).show();
                }
                break;
            default:
                break;
        }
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
