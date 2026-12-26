package com.beamwerks.garage;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Map;

/**
 * The package's settings, as NEMESIS keeps them in /data/nemesis/settings/garage.field:
 * one key=value per line, lines starting with '#' skipped, split at the first '='.
 * The file is replaced whole by a rename, so a changed mtime means new values.
 */
final class Settings {

    static final String ID = "garage.field";

    final Map<String, String> values;

    Settings(Map<String, String> values) {
        this.values = values;
    }

    static File file() {
        return new File(Main.env("GARAGE_SETTINGS", "/data/nemesis/settings/" + ID));
    }

    static Settings load() {
        return load(file());
    }

    static Settings load(File f) {
        Map<String, String> m = new HashMap<String, String>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq);
                if (!m.containsKey(k)) m.put(k, line.substring(eq + 1));
            }
        } catch (IOException e) {
            // no file: NEMESIS older than 1.18.0, or the package is not installed. Defaults below.
        } finally {
            if (r != null) try { r.close(); } catch (IOException ignored) { }
        }
        return new Settings(m);
    }

    String s(String k) {
        return raw(k).trim();
    }

    /** As entered: a password may start or end with a space. */
    String raw(String k) {
        String v = values.get(k);
        return v == null ? "" : v;
    }

    double d(String k, double def) {
        String v = s(k).replace(',', '.');
        if (v.length() == 0) return def;
        try {
            return Double.parseDouble(v);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    boolean on(String k, boolean def) {
        String v = s(k);
        if (v.length() == 0) return def;
        return v.equals("1") || v.equalsIgnoreCase("true") || v.equalsIgnoreCase("on") || v.equalsIgnoreCase("yes");
    }

    /** Re-reads the file only when NEMESIS has replaced it. */
    static final class Watcher {
        private long mtime = Long.MIN_VALUE;
        private long length = -1;
        private Settings cur = new Settings(new HashMap<String, String>());

        Settings current() {
            File f = file();
            long m = f.lastModified();
            long l = f.length();
            if (m != mtime || l != length) {
                mtime = m;
                length = l;
                cur = load();
            }
            return cur;
        }
    }
}
