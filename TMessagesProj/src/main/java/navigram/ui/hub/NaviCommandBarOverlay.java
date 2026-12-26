package navigram.ui.hub;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.BuildConfig;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.NaviEngine.NaviConfig;

import navigram.NaviUiHooks;
import navigram.agent.NaviCommandProcessor;
import navigram.security.SecureConfigStore;

/**
 * Compact edge-to-edge floating Agent button / Command Bar overlay.
 * Automatically hidden when {@code BuildConfig.NAVI_HUB_ENABLED == false} or disabled in settings.
 */
public final class NaviCommandBarOverlay {

    private static final String OVERLAY_TAG = "navi_v6_floating_agent";

    private NaviCommandBarOverlay() {
    }

    public static void attach(BaseFragment host, View rootView, boolean aboveBottomBar) {
        if (host == null || !(rootView instanceof FrameLayout)) {
            return;
        }
        FrameLayout frame = (FrameLayout) rootView;
        View existing = frame.findViewWithTag(OVERLAY_TAG);
        boolean shouldShow = BuildConfig.NAVI_HUB_ENABLED
                && SecureConfigStore.getInstance(frame.getContext()).isFloatingAgentEnabled();
        if (!shouldShow) {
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
        TextView fab = new TextView(ctx);
        fab.setTag(OVERLAY_TAG);
        fab.setText(ctx.getString(R.string.NaviQuickBarLabel));
        fab.setTextColor(Color.WHITE);
        fab.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        fab.setTypeface(Typeface.DEFAULT_BOLD);
        fab.setGravity(Gravity.CENTER);
        fab.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(9), AndroidUtilities.dp(14), AndroidUtilities.dp(9));

        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(AndroidUtilities.dp(20));
        gd.setColor(NaviConfig.getAccentColor());
        gd.setStroke(AndroidUtilities.dp(1), Color.parseColor("#44FFFFFF"));
        fab.setBackground(gd);
        fab.setElevation(AndroidUtilities.dp(7));

        int baseBottomDp = aboveBottomBar ? 68 : 76;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END
        );
        lp.rightMargin = AndroidUtilities.dp(14);
        lp.bottomMargin = AndroidUtilities.dp(baseBottomDp) + AndroidUtilities.navigationBarHeight;
        fab.setLayoutParams(lp);

        fab.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottomInset = extractBottomInset(insets);
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) v.getLayoutParams();
            params.bottomMargin = AndroidUtilities.dp(baseBottomDp) + bottomInset;
            v.setLayoutParams(params);
            return insets;
        });

        fab.setOnClickListener(v -> showQuickCommandDialog(ctx, host));
        fab.setOnLongClickListener(v -> {
            NaviUiHooks.openHub(host);
            return true;
        });

        frame.addView(fab);
    }

    public static void updateVisibility(View rootView) {
        if (!(rootView instanceof FrameLayout)) return;
        View existing = ((FrameLayout) rootView).findViewWithTag(OVERLAY_TAG);
        if (existing != null) {
            boolean show = BuildConfig.NAVI_HUB_ENABLED
                    && SecureConfigStore.getInstance(rootView.getContext()).isFloatingAgentEnabled();
            existing.setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    private static void showQuickCommandDialog(Context ctx, BaseFragment host) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(AndroidUtilities.dp(18), AndroidUtilities.dp(12), AndroidUtilities.dp(18), AndroidUtilities.dp(4));

        EditText et = new EditText(ctx);
        et.setHint(R.string.NaviQuickBarHint);
        box.addView(et);

        new AlertDialog.Builder(ctx)
                .setTitle(R.string.NaviHubTitle)
                .setView(box)
                .setPositiveButton(R.string.NaviRunCommand, (d, w) -> {
                    String cmd = et.getText().toString().trim();
                    if (cmd.isEmpty()) return;
                    NaviCommandProcessor.execute(ctx, cmd, "quick_bar", res -> {
                        if (res.card != null) {
                            View cardView = NaviCardRenderer.renderCard(
                                    ctx,
                                    res.card,
                                    NaviConfig.getCardColor(),
                                    NaviConfig.getAccentColor(),
                                    NaviConfig.getTextColor(),
                                    NaviConfig.getSubTextColor(),
                                    new NaviCardRenderer.ActionHandler() {
                                        @Override
                                        public void onCommand(String command) {
                                            NaviCommandProcessor.execute(ctx, command, "quick_bar", r2 ->
                                                    Toast.makeText(ctx, r2.textReply.isEmpty() ? r2.errorMessage : r2.textReply, Toast.LENGTH_LONG).show());
                                        }

                                        @Override
                                        public void onDraft(String draftText) {
                                            NaviUiHooks.insertDraftOrCopy(ctx, draftText);
                                        }
                                    }
                            );
                            new AlertDialog.Builder(ctx)
                                    .setView(cardView)
                                    .setNegativeButton(R.string.NaviClose, null)
                                    .show();
                        } else {
                            String msg = res.ok ? res.textReply : res.errorMessage;
                            Toast.makeText(ctx, msg.isEmpty() ? "OK" : msg, Toast.LENGTH_LONG).show();
                        }
                    });
                })
                .setNeutralButton(R.string.NaviOpenHub, (d, w) -> NaviUiHooks.openHub(host))
                .setNegativeButton(R.string.NaviCancel, null)
                .show();
    }

    private static int extractBottomInset(WindowInsets insets) {
        if (insets == null) return 0;
        if (Build.VERSION.SDK_INT >= 30) {
            return extractBottomInsetApi30(insets);
        }
        //noinspection deprecation
        return insets.getSystemWindowInsetBottom();
    }

    @android.annotation.TargetApi(30)
    private static int extractBottomInsetApi30(WindowInsets insets) {
        return insets.getInsets(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime()
        ).bottom;
    }
}
