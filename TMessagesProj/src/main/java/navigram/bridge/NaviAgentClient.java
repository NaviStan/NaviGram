package navigram.bridge;

import android.content.Context;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import org.telegram.messenger.BuildConfig;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import navigram.bridge.NaviCardModels.NaviAction;
import navigram.bridge.NaviCardModels.NaviBridgeResponse;
import navigram.bridge.NaviCardModels.NaviCard;
import navigram.security.ConnectionProfile;
import navigram.security.LogRedactor;
import navigram.security.SecureConfigStore;
import navigram.storage.NaviDatabase;
import navigram.storage.NaviExecutors;

/**
 * Universal singleton HTTP bridge client for NaviGram v6.0.
 * Timeouts: connect=3s, read=20s, write=15s (watchdog).
 * Features: X-NAVI-Token header, in-flight dedup, 400ms POST debounce,
 * explicit per-screen Call cancellation, pending_sync queuing, and debug-only Mock mode.
 */
public final class NaviAgentClient {

    public static final int CONNECT_TIMEOUT_MS = 3_000;
    public static final int READ_TIMEOUT_MS = 20_000;
    public static final int WRITE_TIMEOUT_MS = 15_000;
    private static final long DEBOUNCE_MS = 400L;

    public interface Callback {
        void onResult(NaviBridgeResponse response);
    }

    public static final class NaviCall {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private volatile HttpURLConnection connection;
        private volatile ScheduledFuture<?> writeWatchdog;

        void attach(HttpURLConnection conn) {
            this.connection = conn;
            if (cancelled.get()) {
                disconnectQuietly(conn);
            }
        }

        void setWriteWatchdog(ScheduledFuture<?> future) {
            this.writeWatchdog = future;
        }

        void clearWriteWatchdog() {
            ScheduledFuture<?> f = this.writeWatchdog;
            if (f != null) {
                f.cancel(false);
                this.writeWatchdog = null;
            }
        }

        public void cancel() {
            if (cancelled.compareAndSet(false, true)) {
                clearWriteWatchdog();
                disconnectQuietly(connection);
            }
        }

        public boolean isCancelled() {
            return cancelled.get();
        }

        private static void disconnectQuietly(HttpURLConnection conn) {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static volatile NaviAgentClient instance;

    private final Context appContext;
    private final ConcurrentHashMap<String, NaviCall> inFlightByKey = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> lastPostTimestamp = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<NaviCall>> callsByScreen = new ConcurrentHashMap<>();

    private NaviAgentClient(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public static NaviAgentClient getInstance(Context context) {
        if (instance == null) {
            synchronized (NaviAgentClient.class) {
                if (instance == null) {
                    instance = new NaviAgentClient(context);
                }
            }
        }
        return instance;
    }

    public static boolean isMockEffective(Context context) {
        return BuildConfig.NAVI_MOCK_ENABLED && SecureConfigStore.getInstance(context).isMockModePreferred();
    }

    public void cancelScreenCalls(String screenTag) {
        if (screenTag == null) return;
        Set<NaviCall> set = callsByScreen.remove(screenTag);
        if (set != null) {
            for (NaviCall call : set) {
                call.cancel();
            }
            set.clear();
        }
    }

    public void cancelAllCalls() {
        for (NaviCall call : inFlightByKey.values()) {
            call.cancel();
        }
        inFlightByKey.clear();
        for (Set<NaviCall> set : callsByScreen.values()) {
            for (NaviCall call : set) {
                call.cancel();
            }
            set.clear();
        }
        callsByScreen.clear();
    }

    public NaviCall getHealth(boolean refresh, String screenTag, Callback cb) {
        String path = refresh ? "/health?refresh=true" : "/health";
        return executeAsync("GET", path, null, screenTag, false, res -> {
            if (res.ok && SecureConfigStore.getInstance(appContext).getConnectionProfile() == ConnectionProfile.LOCAL) {
                NaviSyncManager.flushPendingAsync(appContext);
            }
            deliver(cb, res);
        });
    }

    public NaviCall runAgent(String goal, String screenTag, Callback cb) {
        JsonObject body = new JsonObject();
        body.addProperty("goal", goal == null ? "" : goal);
        return executeAsync("POST", "/agent/run", body, screenTag, false, cb);
    }

    public NaviCall chat(String message, String systemPrompt, boolean useMemory, String screenTag, Callback cb) {
        JsonObject body = new JsonObject();
        body.addProperty("message", message == null ? "" : message);
        body.addProperty("system_prompt", systemPrompt == null ? "" : systemPrompt);
        body.addProperty("use_memory", useMemory);
        return executeAsync("POST", "/ai/chat", body, screenTag, false, cb);
    }

    public NaviCall remember(String content, String memoryTag, String screenTag, Callback cb) {
        JsonObject body = new JsonObject();
        body.addProperty("content", content == null ? "" : content);
        body.addProperty("tag", memoryTag == null ? "note" : memoryTag);
        body.addProperty("source", "navigram");
        return executeAsync("POST", "/core/remember", body, screenTag, true, cb);
    }

    public NaviCall queryCore(String query, int limit, String screenTag, Callback cb) {
        String encoded = urlEncode(query == null ? "" : query);
        int lim = Math.max(1, Math.min(limit, 100));
        return executeAsync("GET", "/core/query?q=" + encoded + "&limit=" + lim, null, screenTag, false, cb);
    }

    public NaviCall triggerBackup(String screenTag, Callback cb) {
        return executeAsync("POST", "/core/backup", new JsonObject(), screenTag, false, cb);
    }

    public NaviCall sendCommand(String command, String screenTag, Callback cb) {
        JsonObject body = new JsonObject();
        body.addProperty("command", command == null ? "" : command);
        return executeAsync("POST", "/command", body, screenTag, false, cb);
    }

    public NaviCall getConnectorsFeed(String source, String query, int limit, String screenTag, Callback cb) {
        String src = urlEncode(source == null ? "all" : source);
        String q = urlEncode(query == null ? "" : query);
        int lim = Math.max(1, Math.min(limit, 100));
        return executeAsync("GET", "/connectors/feed?source=" + src + "&q=" + q + "&limit=" + lim, null, screenTag, false, cb);
    }

    public NaviCall ingestConnectorEvent(JsonObject eventPayload, String screenTag, Callback cb) {
        return executeAsync("POST", "/connectors/ingest", eventPayload == null ? new JsonObject() : eventPayload, screenTag, true, cb);
    }

    /**
     * Synchronous HTTP POST used by {@link NaviSyncManager} on a background thread.
     */
    boolean postSyncRaw(String path, String payloadJson) {
        if (isMockEffective(appContext)) {
            return true;
        }
        SecureConfigStore store = SecureConfigStore.getInstance(appContext);
        ConnectionProfile profile = store.getConnectionProfile();
        String baseUrl = store.getActiveBridgeUrl();
        ConnectionProfile.ValidationResult vr = ConnectionProfile.validateProfileUrl(profile, baseUrl);
        if (!vr.valid) {
            return false;
        }
        NaviCall call = new NaviCall();
        NaviBridgeResponse res = performHttp(call, "POST", vr.normalizedUrl, path, payloadJson, store.getBridgeTokenCached());
        return res.ok;
    }

    private NaviCall executeAsync(String method, String path, JsonObject jsonBody, String screenTag,
                                  boolean queueOnFailure, Callback cb) {
        String payload = jsonBody == null ? null : jsonBody.toString();
        String dedupKey = method + ":" + path + ":" + (payload == null ? "" : payload.hashCode());

        if ("POST".equals(method)) {
            long now = System.currentTimeMillis();
            Long prev = lastPostTimestamp.get(dedupKey);
            if (prev != null && (now - prev) < DEBOUNCE_MS) {
                deliver(cb, NaviBridgeResponse.error("Duplicate request debounced", 0));
                return new NaviCall();
            }
            lastPostTimestamp.put(dedupKey, now);
        }

        NaviCall call = new NaviCall();
        NaviCall existing = inFlightByKey.putIfAbsent(dedupKey, call);
        if (existing != null && !existing.isCancelled()) {
            deliver(cb, NaviBridgeResponse.error("Identical request already in flight", 0));
            return existing;
        }

        registerScreenCall(screenTag, call);

        NaviExecutors.IO_EXECUTOR.execute(() -> {
            try {
                if (call.isCancelled()) {
                    return;
                }
                if (isMockEffective(appContext)) {
                    NaviBridgeResponse mock = buildMockResponse(method, path, payload);
                    deliver(cb, mock);
                    return;
                }
                SecureConfigStore store = SecureConfigStore.getInstance(appContext);
                if (!store.isWarmed()) {
                    store.warmUp();
                }
                ConnectionProfile profile = store.getConnectionProfile();
                String baseUrl = store.getActiveBridgeUrl();
                ConnectionProfile.ValidationResult vr = ConnectionProfile.validateProfileUrl(profile, baseUrl);
                if (!vr.valid) {
                    if (queueOnFailure && payload != null) {
                        enqueueOffline(path, payload);
                    }
                    deliver(cb, NaviBridgeResponse.error("Invalid bridge URL for profile " + profile.getId(), 0));
                    return;
                }

                NaviBridgeResponse res = performHttp(call, method, vr.normalizedUrl, path, payload, store.getBridgeTokenCached());
                if (!res.ok && queueOnFailure && payload != null && res.httpCode == 0) {
                    enqueueOffline(path, payload);
                }
                if (!call.isCancelled()) {
                    deliver(cb, res);
                }
            } finally {
                inFlightByKey.remove(dedupKey, call);
                unregisterScreenCall(screenTag, call);
                call.clearWriteWatchdog();
            }
        });
        return call;
    }

    private void enqueueOffline(String path, String payloadJson) {
        try {
            NaviDatabase.getInstance(appContext).enqueuePendingSync(path, payloadJson);
            NaviSyncManager.scheduleForActiveProfile(appContext);
        } catch (Throwable ignored) {
        }
    }

    private NaviBridgeResponse performHttp(NaviCall call, String method, String baseUrl, String path,
                                           String jsonBody, String token) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(baseUrl + path);
            conn = (HttpURLConnection) url.openConnection();
            call.attach(conn);
            conn.setRequestMethod(method);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setUseCaches(false);
            conn.setRequestProperty("Accept", "application/json");
            if (token != null && !token.isEmpty()) {
                conn.setRequestProperty("X-NAVI-Token", token);
            }
            if (jsonBody != null && "POST".equalsIgnoreCase(method)) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
                final HttpURLConnection ref = conn;
                ScheduledFuture<?> watchdog = NaviExecutors.TIMER_EXECUTOR.schedule(() -> {
                    try {
                        ref.disconnect();
                    } catch (Throwable ignored) {
                    }
                }, WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                call.setWriteWatchdog(watchdog);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                    os.flush();
                } finally {
                    call.clearWriteWatchdog();
                }
            }

            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String body = readStream(is);
            return NaviCardParser.parse(body, code);
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            return NaviBridgeResponse.error(LogRedactor.redact(msg), 0);
        } finally {
            call.clearWriteWatchdog();
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private NaviBridgeResponse buildMockResponse(String method, String path, String payload) {
        JsonObject data = new JsonObject();
        if (path.startsWith("/health")) {
            data.addProperty("bridge", "mock");
            data.addProperty("primary", "offline");
            data.addProperty("local", "mock-ready");
            data.addProperty("gemini", "demo");
            data.addProperty("openrouter", "off");
            NaviCard card = new NaviCard(
                    "NAVI Bridge (Mock Demo)",
                    "Simulated local v6.0 bridge active. Safe offline demo mode without live server.",
                    Arrays.asList("MOCK", "SCHEMA v1", "OFFLINE SAFE"),
                    Arrays.asList(
                            new NaviAction("Run /status", "command", "/status"),
                            new NaviAction("Copy Diagnostic", "copy", "NaviGram v6.0 Mock Active")
                    )
            );
            return new NaviBridgeResponse(true, "1", card, data.toString(), card.summary, "", 200);
        }
        if (path.startsWith("/connectors/feed")) {
            JsonArray arr = new JsonArray();
            JsonObject ev = new JsonObject();
            ev.addProperty("source", "telegram");
            ev.addProperty("title", "Mock Watchlist Hit");
            ev.addProperty("text", "Demo event generated in NAVI Mock mode.");
            arr.add(ev);
            data.add("events", arr);
            NaviCard card = new NaviCard(
                    "Unified Feed (Mock)",
                    "Showing synthetic demo events because NAVI_MOCK_ENABLED is active.",
                    Collections.singletonList("MOCK"),
                    Collections.singletonList(new NaviAction("Refresh", "command", "/events"))
            );
            return new NaviBridgeResponse(true, "1", card, data.toString(), card.summary, "", 200);
        }
        String echo = payload == null ? path : payload;
        String summary = "Mock response for " + method + " " + path + "\n" + LogRedactor.redact(echo);
        data.addProperty("reply", summary);
        NaviCard card = new NaviCard(
                "NAVI Demo Card",
                summary,
                Arrays.asList("MOCK", "v6.0"),
                Arrays.asList(
                        new NaviAction("Insert Draft", "draft", "Draft reply from NAVI v6.0 demo."),
                        new NaviAction("Copy", "copy", summary),
                        new NaviAction("Open Local Docs", "url", "http://127.0.0.1:8090/docs")
                )
        );
        return new NaviBridgeResponse(true, "1", card, data.toString(), summary, "", 200);
    }

    private void registerScreenCall(String screenTag, NaviCall call) {
        if (screenTag == null || screenTag.isEmpty()) return;
        Set<NaviCall> set = callsByScreen.get(screenTag);
        if (set == null) {
            Set<NaviCall> created = Collections.newSetFromMap(new ConcurrentHashMap<NaviCall, Boolean>());
            Set<NaviCall> prev = callsByScreen.putIfAbsent(screenTag, created);
            set = prev != null ? prev : created;
        }
        set.add(call);
    }

    private void unregisterScreenCall(String screenTag, NaviCall call) {
        if (screenTag == null || screenTag.isEmpty()) return;
        Set<NaviCall> set = callsByScreen.get(screenTag);
        if (set != null) {
            set.remove(call);
        }
    }

    private static void deliver(Callback cb, NaviBridgeResponse res) {
        if (cb == null) return;
        NaviExecutors.postToMain(() -> cb.onResult(res));
    }

    private static String readStream(InputStream is) {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Exception ignored) {
        }
        return sb.toString().trim();
    }

    private static String urlEncode(String v) {
        try {
            return URLEncoder.encode(v == null ? "" : v, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return "";
        }
    }
}
