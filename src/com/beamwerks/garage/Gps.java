package com.beamwerks.garage;

import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The head unit's position, read from "dumpsys location" (Android 4.4). Every fix the location
 * service gets lands in its "Last Known Locations", and the gps service of this package keeps the
 * GPS running, so the newest gps entry is at most a second or two old while the car is on.
 */
final class Gps {

    static final class Fix {
        String provider;
        double lat, lon;
        long etMs = -1;          // elapsedRealtime of the fix, -1 if not shown
        double vel = -1;         // m/s, -1 if not shown
        double acc = -1;         // metres, -1 if not shown
        long ageMs = -1;         // -1 if unknown
        String raw;

        String describe() {
            return provider + " " + fmt6(lat) + "," + fmt6(lon)
                    + (acc >= 0 ? " acc=" + Math.round(acc) + "m" : "")
                    + (vel >= 0 ? " vel=" + Main.fmt1(vel) + "m/s" : "")
                    + (ageMs >= 0 ? " age=" + ageMs / 1000 + "s" : "");
        }
    }

    // 4.4: "Location[gps 40.045238,-105.092498 acc=10 et=+2d3h4m5s678ms alt=1600.0 vel=12.5 bear=90.0 {Bundle[...]}]"
    // String.format follows the locale, so the decimal mark may be a comma: "40,045238,-105,092498".
    static final Pattern LOC = Pattern.compile(
            "Location\\[([A-Za-z_]+)\\s+(-?\\d+)[.,](\\d+),(-?\\d+)[.,](\\d+)([^\\]]*)");
    static final Pattern ET = Pattern.compile("\\bet=\\+?([0-9dhms]+)");
    static final Pattern VEL = Pattern.compile("\\bvel=(-?\\d+(?:[.,]\\d+)?(?:E-?\\d+)?)");
    static final Pattern ACC = Pattern.compile("\\bacc=(\\d+(?:[.,]\\d+)?)");
    static final Pattern DUR = Pattern.compile("(\\d+)(ms|d|h|m|s)");

    static String dumpsys() {
        String file = System.getenv("GARAGE_DUMPSYS_FILE");      // host testing only
        try {
            if (file != null) return Main.readAll(new FileInputStream(file));
            return Main.run(8000, "/system/bin/dumpsys", "location");
        } catch (Exception e) {
            return "";
        }
    }

    static List<Fix> parse(String dump, long nowElapsed) {
        List<Fix> list = new ArrayList<Fix>();
        Matcher m = LOC.matcher(dump);
        while (m.find()) {
            Fix f = new Fix();
            f.provider = m.group(1);
            try {
                f.lat = Double.parseDouble(m.group(2) + "." + m.group(3));
                f.lon = Double.parseDouble(m.group(4) + "." + m.group(5));
            } catch (NumberFormatException e) {
                continue;
            }
            if (f.lat == 0 && f.lon == 0) continue;
            if (Math.abs(f.lat) > 90 || Math.abs(f.lon) > 180) continue;
            String rest = m.group(6);
            Matcher et = ET.matcher(rest);
            if (et.find()) f.etMs = parseDuration(et.group(1));
            Matcher v = VEL.matcher(rest);
            if (v.find()) f.vel = num(v.group(1), -1);
            Matcher a = ACC.matcher(rest);
            if (a.find()) f.acc = num(a.group(1), -1);
            if (f.etMs >= 0 && nowElapsed > 0) f.ageMs = Math.max(0, nowElapsed - f.etMs);
            f.raw = m.group(0);
            list.add(f);
        }
        return list;
    }

    static double num(String s, double def) {
        try {
            return Double.parseDouble(s.replace(',', '.'));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** Best fix: gps over fused over network over the rest; the newest one within a provider. */
    static Fix best(List<Fix> all) {
        String[] order = { "gps", "fused", "network", null };
        for (int i = 0; i < order.length; i++) {
            Fix best = null;
            for (int j = 0; j < all.size(); j++) {
                Fix f = all.get(j);
                if (order[i] != null && !f.provider.equals(order[i])) continue;
                if (best == null || f.etMs > best.etMs) best = f;
            }
            if (best != null) return best;
        }
        return null;
    }

    static Fix now() {
        return best(parse(dumpsys(), elapsedRealtime()));
    }

    /** "+1d2h3m4s567ms" -> ms. */
    static long parseDuration(String s) {
        Matcher m = DUR.matcher(s);
        long ms = 0;
        boolean any = false;
        while (m.find()) {
            long n = Long.parseLong(m.group(1));
            String u = m.group(2);
            if (u.equals("d")) ms += n * 86400000L;
            else if (u.equals("h")) ms += n * 3600000L;
            else if (u.equals("m")) ms += n * 60000L;
            else if (u.equals("s")) ms += n * 1000L;
            else ms += n;
            any = true;
        }
        return any ? ms : -1;
    }

    /**
     * android.os.SystemClock.elapsedRealtime(), the clock a Location's et= is on. Under app_process
     * the framework is there; otherwise /proc/uptime, which counts the same time since boot.
     */
    static long elapsedRealtime() {
        String fake = System.getenv("GARAGE_FAKE_ELAPSED_MS");   // host testing only
        if (fake != null) return Long.parseLong(fake);
        try {
            Class<?> c = Class.forName("android.os.SystemClock");
            return ((Long) c.getMethod("elapsedRealtime").invoke(null)).longValue();
        } catch (Throwable t) {
            // fall through
        }
        try {
            String up = Main.readAll(new FileInputStream("/proc/uptime")).trim();
            int sp = up.indexOf(' ');
            return (long) (Double.parseDouble(sp > 0 ? up.substring(0, sp) : up) * 1000);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** Same equirectangular approximation as the Garmin field's Utils.computeDistanceFromHome. */
    static double distanceM(double lat1, double lon1, double lat2, double lon2) {
        double lat = (lat1 + lat2) / 2 * 0.01745329252;
        double dx = 111.3 * Math.cos(lat) * (lon1 - lon2);
        double dy = 111.3 * (lat1 - lat2);
        return 1000 * Math.sqrt(dx * dx + dy * dy);
    }

    static String fmt6(double v) {
        return String.format(java.util.Locale.US, "%.6f", v);
    }
}
