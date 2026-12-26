package navigram;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import navigram.storage.NaviDatabase;

/**
 * Real SQLite 3.45.1 (WAL + FTS5 + VACUUM INTO) test backend driven via a persistent
 * Python 3.12 sqlite3 worker over stdin/stdout JSON lines.
 */
final class PythonSqliteTestBackend implements NaviDatabase.SqlBackend {

    private static final Gson GSON = new Gson();
    private final File dbFile;
    private Process proc;
    private BufferedWriter writer;
    private BufferedReader reader;

    private static final String PY_WORKER = ""
            + "import json, sqlite3, sys\n"
            + "db_path = sys.argv[1]\n"
            + "conn = sqlite3.connect(db_path, timeout=5.0, isolation_level=None)\n"
            + "for line in sys.stdin:\n"
            + "    line = line.strip()\n"
            + "    if not line:\n"
            + "        continue\n"
            + "    req = json.loads(line)\n"
            + "    op = req['op']\n"
            + "    try:\n"
            + "        if op == 'exec':\n"
            + "            sql = req['sql']\n"
            + "            args = req.get('args') or []\n"
            + "            conn.execute(sql, args)\n"
            + "            resp = {'ok': True}\n"
            + "        elif op == 'query':\n"
            + "            cur = conn.execute(req['sql'], req.get('args') or [])\n"
            + "            rows = [['' if v is None else str(v) for v in r] for r in cur.fetchall()]\n"
            + "            resp = {'ok': True, 'rows': rows}\n"
            + "        elif op == 'vacuum_into':\n"
            + "            dst = req['dst'].replace(\"'\", \"''\")\n"
            + "            conn.execute('PRAGMA wal_checkpoint(FULL);')\n"
            + "            conn.execute(f\"VACUUM INTO '{dst}'\")\n"
            + "            resp = {'ok': True}\n"
            + "        elif op == 'close':\n"
            + "            conn.close()\n"
            + "            print(json.dumps({'ok': True}), flush=True)\n"
            + "            break\n"
            + "        else:\n"
            + "            resp = {'ok': False, 'error': 'unknown op'}\n"
            + "    except Exception as e:\n"
            + "        resp = {'ok': False, 'error': str(e)}\n"
            + "    print(json.dumps(resp), flush=True)\n";

    PythonSqliteTestBackend(File dbFile) {
        this.dbFile = dbFile;
        startWorker();
    }

    private void startWorker() {
        try {
            ProcessBuilder pb = new ProcessBuilder("python3", "-c", PY_WORKER, dbFile.getAbsolutePath());
            pb.redirectErrorStream(false);
            proc = pb.start();
            writer = new BufferedWriter(new OutputStreamWriter(proc.getOutputStream(), StandardCharsets.UTF_8));
            reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new RuntimeException("Failed to start Python SQLite test worker", e);
        }
    }

    private synchronized JsonObject send(JsonObject req) {
        try {
            writer.write(GSON.toJson(req));
            writer.newLine();
            writer.flush();
            String line = reader.readLine();
            if (line == null) {
                throw new RuntimeException("SQLite worker exited unexpectedly");
            }
            JsonObject resp = JsonParser.parseString(line).getAsJsonObject();
            if (!resp.get("ok").getAsBoolean()) {
                throw new RuntimeException("SQLite error: " + resp.get("error").getAsString());
            }
            return resp;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public void execSql(String sql, Object[] args) {
        JsonObject req = new JsonObject();
        req.addProperty("op", "exec");
        req.addProperty("sql", sql);
        if (args != null) {
            JsonArray arr = new JsonArray();
            for (Object a : args) {
                if (a == null) arr.add((String) null);
                else if (a instanceof Number) arr.add((Number) a);
                else if (a instanceof Boolean) arr.add((Boolean) a);
                else arr.add(String.valueOf(a));
            }
            req.add("args", arr);
        }
        send(req);
    }

    @Override
    public List<String[]> query(String sql, String[] args) {
        JsonObject req = new JsonObject();
        req.addProperty("op", "query");
        req.addProperty("sql", sql);
        if (args != null) {
            JsonArray arr = new JsonArray();
            for (String a : args) arr.add(a);
            req.add("args", arr);
        }
        JsonObject resp = send(req);
        List<String[]> out = new ArrayList<>();
        for (JsonElement el : resp.getAsJsonArray("rows")) {
            JsonArray r = el.getAsJsonArray();
            String[] row = new String[r.size()];
            for (int i = 0; i < r.size(); i++) {
                row[i] = r.get(i).getAsString();
            }
            out.add(row);
        }
        return out;
    }

    @Override public void beginTransaction() { execSql("BEGIN", null); }
    @Override public void setTransactionSuccessful() {}
    @Override public void endTransaction() { execSql("COMMIT", null); }
    @Override public File getDatabaseFile() { return dbFile; }

    @Override
    public synchronized void close() {
        if (proc != null && proc.isAlive()) {
            try {
                JsonObject req = new JsonObject();
                req.addProperty("op", "close");
                writer.write(GSON.toJson(req));
                writer.newLine();
                writer.flush();
                reader.readLine();
            } catch (Exception ignored) {
            }
            proc.destroy();
            try {
                proc.waitFor();
            } catch (InterruptedException ignored) {
            }
        }
    }

    @Override
    public synchronized void reopen() {
        close();
        startWorker();
    }

    @Override
    public boolean vacuumInto(File dst) {
        if (dst.exists()) //noinspection ResultOfMethodCallIgnored
            dst.delete();
        JsonObject req = new JsonObject();
        req.addProperty("op", "vacuum_into");
        req.addProperty("dst", dst.getAbsolutePath());
        send(req);
        return dst.exists() && dst.length() > 0;
    }
}
