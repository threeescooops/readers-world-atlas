package io.github.threeescooops.readersatlas;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

final class Ledger {
    private static final String SITE = "https://threeescooops.github.io/readers-world-atlas/";
    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_ROWS = 20000;
    final int books;
    final int countries;
    final long checked;
    // The request's start time, not its completion time. A slow earlier request
    // must never replace a newer foreground read or a confirmed book save.
    final long fetchedAt;
    final String readEndpoint;

    Ledger(int books, int countries, long checked, long fetchedAt) {
        this(books, countries, checked, fetchedAt, null);
    }

    private Ledger(int books, int countries, long checked, long fetchedAt, String readEndpoint) {
        this.books = books;
        this.countries = countries;
        this.checked = checked;
        this.fetchedAt = fetchedAt;
        this.readEndpoint = readEndpoint;
    }

    static final class Request {
        private volatile boolean cancelled;
        private volatile HttpURLConnection connection;
        void attach(HttpURLConnection value) throws IOException {
            connection = value;
            check();
        }
        void check() throws InterruptedIOException {
            if (cancelled || Thread.currentThread().isInterrupted()) {
                HttpURLConnection value = connection;
                if (value != null) value.disconnect();
                throw new InterruptedIOException("Ledger request stopped");
            }
        }
        void cancel() {
            cancelled = true;
            HttpURLConnection value = connection;
            if (value != null) value.disconnect();
        }
    }

    static String read(InputStream stream) throws IOException {
        try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Ledger request stopped");
                if (out.size() + n > MAX_RESPONSE_BYTES) throw new IOException("Ledger response too large");
                out.write(buffer, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static JSONObject config(Context context) throws IOException, JSONException {
        return new JSONObject(read(context.getAssets().open("ledger.json")));
    }

    static Ledger last(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("ledger", Context.MODE_PRIVATE);
        if (prefs.contains("checked")) {
            long checked = prefs.getLong("checked", 0);
            return new Ledger(prefs.getInt("books", 0), prefs.getInt("countries", 0), checked,
                prefs.getLong("fetchedAt", checked));
        }
        try {
            JSONObject data = config(context);
            return new Ledger(data.getInt("books"), data.getInt("countries"), 0, 0);
        } catch (IOException | JSONException e) {
            throw new IllegalStateException("Bundled ledger unavailable", e);
        }
    }

    // Commit and render under the same lock so concurrent bridge/job results
    // cannot render out of order after the newer snapshot has been saved.
    static synchronized boolean publish(Context context, Ledger fresh) {
        SharedPreferences prefs = context.getSharedPreferences("ledger", Context.MODE_PRIVATE);
        long previous = prefs.getLong("fetchedAt", prefs.getLong("checked", 0));
        // Recover if the device clock was corrected after an earlier update.
        if (previous <= System.currentTimeMillis() + 60000 && fresh.fetchedAt <= previous) return false;
        if (!prefs.edit().putInt("books", fresh.books).putInt("countries", fresh.countries)
                .putLong("checked", fresh.checked).putLong("fetchedAt", fresh.fetchedAt).commit()) {
            Log.w("ReadersAtlas", "Reading totals could not be saved");
            return false;
        }
        if (fresh.readEndpoint != null && !fresh.readEndpoint.isEmpty())
            context.getSharedPreferences("ledger-network", Context.MODE_PRIVATE).edit()
                .putString("endpoint", fresh.readEndpoint).commit();
        ReadingWidget.updateAll(context, fresh);
        return true;
    }

    static Ledger fromBridge(Context context, String message) throws IOException, JSONException {
        if (message == null || message.length() > MAX_RESPONSE_BYTES) throw new JSONException("Invalid ledger size");
        JSONObject incoming = new JSONObject(message);
        JSONObject settings = config(context);
        if (incoming.optInt("version", 0) != 1 || !settings.getString("sheet").equals(incoming.optString("sheet")))
            throw new JSONException("Wrong ledger source");
        Object timestamp = incoming.opt("fetchedAt");
        if (!(timestamp instanceof Number)) throw new JSONException("Missing ledger timestamp");
        double time = ((Number) timestamp).doubleValue();
        if (time <= 0 || time != Math.rint(time) || time > System.currentTimeMillis() + 60000)
            throw new JSONException("Invalid ledger timestamp");
        if (incoming.has("live") && !incoming.optBoolean("live", false)) throw new JSONException("Saved ledger is not live");
        String endpoint = incoming.has("endpoint") ? incoming.getString("endpoint") : null;
        if (endpoint != null && !validEndpoint(endpoint)) throw new JSONException("Invalid sheet endpoint");
        Ledger fresh = countRows(incoming.getJSONArray("rows"), settings.getJSONObject("aliases"), (long) time);
        return new Ledger(fresh.books, fresh.countries, fresh.checked, fresh.fetchedAt, endpoint);
    }

    static Ledger fetch(Context context) throws IOException, JSONException {
        return fetch(context, new Request());
    }

    static Ledger fetch(Context context, Request request) throws IOException, JSONException {
        long started = System.currentTimeMillis();
        JSONObject settings = config(context);
        String sheet = settings.getString("sheet");
        String endpoint = endpoint(context, sheet, request, started);
        request.check();
        if (!endpoint.isEmpty()) {
            // Apps Script returns freshly flushed sheet rows after a book save.
            // If it fails, retain the saved totals instead of switching to an
            // older Google Visualization export or bundled snapshot.
            JSONObject reply = new JSONObject(get(endpoint + "?_=" + started, request));
            if (!reply.optBoolean("ok", false) || !sheet.equals(reply.optString("sheet")))
                throw new JSONException("Invalid live ledger response");
            return countRows(reply.getJSONArray("rows"), settings.getJSONObject("aliases"), started);
        }
        String url = "https://docs.google.com/spreadsheets/d/" + sheet
            + "/gviz/tq?gid=0&headers=1&tqx=out%3Ajson&tq=select%20A%2CB%2CC%2CD%2CE%20where%20A%20is%20not%20null&_=" + started;
        String reply = get(url, request).trim();
        int start = reply.indexOf('{'), end = reply.lastIndexOf('}');
        if (start < 0 || end < start) throw new JSONException("Missing sheet response");
        return countRows(sheetRows(new JSONObject(reply.substring(start, end + 1))), settings.getJSONObject("aliases"), started);
    }

    private static String endpoint(Context context, String sheet, Request request, long started) throws IOException {
        SharedPreferences saved = context.getSharedPreferences("ledger-network", Context.MODE_PRIVATE);
        String prior = saved.getString("endpoint", null);
        if (prior == null) {
            try { prior = checkedEndpoint(new JSONObject(read(context.getAssets().open("sheet-config.json"))), sheet); }
            catch (IOException | JSONException e) { prior = ""; }
        }
        try {
            String current = checkedEndpoint(new JSONObject(get(SITE + "sheet-config.json?_=" + started, request)), sheet);
            // An owner's one-time in-app connection can precede the public
            // config deployment. Empty means unconfigured, not disconnected.
            if (current.isEmpty() && validEndpoint(prior) && !prior.isEmpty()) return prior;
            saved.edit().putString("endpoint", current).apply();
            return current;
        } catch (IOException | JSONException e) {
            request.check();
            // A temporary config outage does not forget a previously connected
            // write/read service. No secret is stored or sent by this reader.
            return validEndpoint(prior) ? prior : "";
        }
    }

    private static String checkedEndpoint(JSONObject value, String sheet) throws JSONException {
        if (value.optInt("version", 0) != 1 || !sheet.equals(value.optString("sheet")))
            throw new JSONException("Wrong sheet configuration");
        String endpoint = value.getString("endpoint");
        if (!validEndpoint(endpoint)) throw new JSONException("Invalid sheet endpoint");
        return endpoint;
    }

    private static boolean validEndpoint(String value) {
        return value != null && (value.isEmpty()
            || value.matches("https://script\\.google\\.com/macros/s/[A-Za-z0-9_-]+/exec"));
    }

    private static String get(String address, Request token) throws IOException {
        token.check();
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        token.attach(connection);
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(12000);
        connection.setUseCaches(false);
        connection.setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0");
        connection.setRequestProperty("Pragma", "no-cache");
        try {
            if (connection.getResponseCode() != 200) throw new IOException("Ledger unavailable");
            String response = read(connection.getInputStream());
            token.check();
            return response;
        } finally {
            connection.disconnect();
        }
    }

    private static String cell(JSONArray cells, int index) {
        JSONObject entry = cells.optJSONObject(index);
        if (entry == null) return "";
        return entry.isNull("f") ? (entry.isNull("v") ? "" : entry.optString("v")) : entry.optString("f");
    }

    static JSONArray sheetRows(JSONObject data) throws JSONException {
        if (!"ok".equals(data.optString("status"))) throw new JSONException("Invalid sheet status");
        JSONArray entries = data.getJSONObject("table").getJSONArray("rows");
        if (entries.length() > MAX_ROWS) throw new JSONException("Too many ledger rows");
        JSONArray rows = new JSONArray();
        String[] fields = {"Title", "Author", "Genre", "Gender", "Country"};
        for (int i = 0; i < entries.length(); i++) {
            JSONArray cells = entries.getJSONObject(i).optJSONArray("c");
            if (cells == null) continue;
            JSONObject row = new JSONObject();
            for (int column = 0; column < fields.length; column++) row.put(fields[column], cell(cells, column));
            rows.put(row);
        }
        return rows;
    }

    static Ledger count(JSONObject data, JSONObject aliases) throws JSONException {
        return countRows(sheetRows(data), aliases, System.currentTimeMillis());
    }

    private static String trim(String value) {
        // Match JavaScript String.trim(), including non-breaking spaces and a BOM.
        return value.replaceAll("^[\\s\\p{Z}\\ufeff]+|[\\s\\p{Z}\\ufeff]+$", "");
    }

    static Ledger countRows(JSONArray rows, JSONObject aliases, long fetchedAt) throws JSONException {
        if (rows.length() > MAX_ROWS) throw new JSONException("Too many ledger rows");
        int books = 0;
        Set<String> countries = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String title = row.isNull("Title") ? "" : trim(row.optString("Title"));
            String country = row.isNull("Country") ? "" : trim(row.optString("Country"));
            if (title.isEmpty() || country.isEmpty()) continue;
            books++;
            String key = Normalizer.normalize(country, Normalizer.Form.NFD).replaceAll("[\\u0300-\\u036f]", "")
                .toLowerCase(Locale.ROOT).replace("&", " and ").replaceAll("[^a-z0-9]+", " ").trim();
            String canonical = aliases.optString(key, key);
            if (!canonical.isEmpty()) countries.add(canonical);
        }
        return new Ledger(books, countries.size(), System.currentTimeMillis(), fetchedAt);
    }
}
