package navigram.connectors;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

import org.telegram.messenger.R;

import java.util.ArrayList;
import java.util.List;

import navigram.storage.NaviExecutors;

/**
 * Lightweight exported share target for ACTION_SEND / ACTION_SEND_MULTIPLE.
 * Never alters Telegram's LaunchActivity.
 */
public final class NaviShareActivity extends Activity {

    public static final int MAX_TEXT_CHARS = 32_768;
    public static final int MAX_MULTIPLE_ITEMS = 20;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleShareIntent(getIntent());
        finish();
    }

    private void handleShareIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        String subject = intent.getStringExtra(Intent.EXTRA_SUBJECT);
        List<String> payloads = new ArrayList<>();

        if (Intent.ACTION_SEND.equals(action)) {
            CharSequence txt = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (txt != null) {
                payloads.add(txt.toString());
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<CharSequence> list = intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT);
            if (list != null) {
                int cap = Math.min(list.size(), MAX_MULTIPLE_ITEMS);
                for (int i = 0; i < cap; i++) {
                    CharSequence item = list.get(i);
                    if (item != null) {
                        payloads.add(item.toString());
                    }
                }
            }
        }

        if (payloads.isEmpty()) {
            Toast.makeText(this, R.string.NaviShareBlocked, Toast.LENGTH_SHORT).show();
            return;
        }

        int totalLen = 0;
        for (String p : payloads) {
            totalLen += p.length();
            if (totalLen > MAX_TEXT_CHARS) {
                Toast.makeText(this, R.string.NaviShareTooLarge, Toast.LENGTH_SHORT).show();
                return;
            }
        }

        ExternalLinkAdapter adapter = new ExternalLinkAdapter(getApplicationContext());
        NaviExecutors.IO_EXECUTOR.execute(() -> {
            int saved = 0;
            String lastSource = "";
            for (String p : payloads) {
                List<EventEnvelope> envs = adapter.processAndPublish(p, subject);
                saved += envs.size();
                if (!envs.isEmpty()) {
                    lastSource = envs.get(envs.size() - 1).source;
                }
            }
            final int totalSaved = saved;
            final String srcLabel = lastSource;
            NaviExecutors.postToMain(() -> {
                if (totalSaved > 0) {
                    Toast.makeText(getApplicationContext(),
                            getString(R.string.NaviShareSaved, srcLabel + " ×" + totalSaved),
                            Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(getApplicationContext(),
                            R.string.NaviShareBlocked,
                            Toast.LENGTH_SHORT).show();
                }
            });
        });
    }
}
