package io.github.threeescooops.readersatlas;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

final class Ledger {
    final int books;
    final int countries;
    final long checked;

    Ledger(int books, int countries, long checked) {
        this.books = books;
        this.countries = countries;
        this.checked = checked;
    }

    static String read(InputStream stream) throws IOException {
        try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static JSONObject config(Context context) throws IOException, JSONException {
        return new JSONObject(read(context.getAssets().open("ledger.json")));
    }

    static Ledger last(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("ledger", Context.MODE_PRIVATE);
        if (prefs.contains("checked")) {
            return new Ledger(prefs.getInt("books", 0), prefs.getInt("countries", 0), prefs.getLong("checked", 0));
        }
        try {
            JSONObject data = config(context);
            return new Ledger(data.getInt("books"), data.getInt("countries"), 0);
        } catch (IOException | JSONException e) {
            throw new IllegalStateException("Bundled ledger unavailable", e);
        }
    }

    void save(Context context) {
        context.getSharedPreferences("ledger", Context.MODE_PRIVATE).edit().putInt("books", books)
            .putInt("countries", countries).putLong("checked", checked).apply();
    }

    static Ledger fetch(Context context) throws IOException, JSONException {
        JSONObject data = config(context);
        URL url = new URL("https://docs.google.com/spreadsheets/d/" + data.getString("sheet")
            + "/gviz/tq?gid=0&headers=1&tqx=out%3Ajson&tq=select%20A%2CE%20where%20A%20is%20not%20null");
        HttpURLConnection request = (HttpURLConnection) url.openConnection();
        request.setConnectTimeout(10000);
        request.setReadTimeout(12000);
        request.setUseCaches(false);
        try {
            if (request.getResponseCode() != 200) throw new IOException("Sheet unavailable");
            String reply = read(request.getInputStream()).trim();
            int start = reply.indexOf('{'), end = reply.lastIndexOf('}');
            if (start < 0 || end < start) throw new JSONException("Missing sheet response");
            return count(new JSONObject(reply.substring(start, end + 1)), data.getJSONObject("aliases"));
        } finally {
            request.disconnect();
        }
    }

    private static String cell(JSONArray cells, int index) {
        JSONObject entry = cells.optJSONObject(index);
        if (entry == null) return "";
        return entry.isNull("f") ? (entry.isNull("v") ? "" : entry.optString("v")) : entry.optString("f");
    }

    static Ledger count(JSONObject data, JSONObject aliases) throws JSONException {
        if (!"ok".equals(data.optString("status"))) throw new JSONException("Invalid sheet status");
        JSONArray rows = data.getJSONObject("table").getJSONArray("rows");
        int books = 0;
        Set<String> countries = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONArray cells = rows.getJSONObject(i).optJSONArray("c");
            if (cells == null || cell(cells, 0).isEmpty()) continue;
            String country = cell(cells, 1);
            if (country.isEmpty()) continue;
            books++;
            String key = Normalizer.normalize(country, Normalizer.Form.NFD).replaceAll("[\\u0300-\\u036f]", "")
                .toLowerCase(Locale.ROOT).replace("&", " and ").replaceAll("[^a-z0-9]+", " ").trim();
            if (!key.isEmpty()) countries.add(aliases.optString(key, key));
        }
        return new Ledger(books, countries.size(), System.currentTimeMillis());
    }
}
