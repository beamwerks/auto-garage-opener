package com.beamwerks.garage;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Auto Garage Opener for NEMESIS head units (Gen5W, Android 4.4): the GarageField data field for
 * Garmin watches, moved into the car. It watches the car's GPS and calls your open and close URLs as you drive
 * home and away, with the settings the Garmin field has.
 *
 * Started by bin/run.sh under app_process. Commands:
 *   daemon     the geofence loop (service garage.field/geofence, root)
 *   keepgps    holds a GPS request so fixes keep coming (service garage.field/gps, uid system)
 *   test       GPS and network check for the Test button; never moves the door
 *   open|close fire that URL now (the Open Now / Close Now buttons)
 *   sethome    make the current position home (the Set button)
 *   gps        print every position dumpsys reports (for a shell)
 *
 * Only APIs that exist on API 19.
 */
public final class Main {

    static final long MAX_FIX_AGE_MS = 10000;     // older fixes are not acted on
    static final double MAX_ACC_M = 50;           // nor less accurate ones
    static final long NO_FIX_STATUS_MS = 30000;   // after this long without one, say so

    // ---- the geofence loop ----------------------------------------------------------------------

    static void daemon() throws InterruptedException {
        log("garage.field " + VERSION + " start, uid " + uid());
        zone();
        Settings.Watcher watch = new Settings.Watcher();
        Geofence g = new Geofence();
        Status status = new Status();
        String homeKey = null;
        boolean wasEnabled = true;
        long lastGoodFix = mono();
        long lastEt = Long.MIN_VALUE, lastEtChange = mono();
        String lastNote = "";

        while (true) {
            long now = mono();
            Config c = new Config(watch.current());
            String note;
            long sleep = 1000;

            if (!c.enabled) {
                if (wasEnabled) log("turned off");
                wasEnabled = false;
                g.reset();
                note = "Off. Turn on Open and Close Automatically to start.";
                status.set(note, true, now);
                sleep(3000);
                continue;
            }
            if (!wasEnabled) log("turned on");
            wasEnabled = true;
            if (!c.homeSet()) {
                g.reset();
                homeKey = null;
                status.set("Set your home location: enter it, or park at the garage and press Set.", true, now);
                sleep(3000);
                continue;
            }
            if (!c.urlsSet()) {
                g.reset();
                status.set("Enter the open and close URLs.", true, now);
                sleep(3000);
                continue;
            }
            if (!c.homeKey().equals(homeKey)) {
                if (homeKey != null) log("home moved to " + c.homeKey() + ", starting over");
                homeKey = c.homeKey();
                g.reset();
            }

            Gps.Fix f = Gps.now();
            // a fix's age from its et=; without one, from how long it has stayed the same
            if (f != null && f.ageMs < 0) {
                if (f.etMs != lastEt) {
                    lastEt = f.etMs;
                    lastEtChange = now;
                }
                f.ageMs = now - lastEtChange;
            }
            String bad = f == null ? "no GPS position"
                    : f.ageMs > MAX_FIX_AGE_MS ? "GPS position " + f.ageMs / 1000 + " s old"
                    : f.acc > MAX_ACC_M ? "GPS accuracy " + Math.round(f.acc) + " m"
                    : null;

            if (bad == null) {
                lastGoodFix = now;
                int before = g.state;
                int action = g.step(f, now, c);
                if (g.jumpedM >= 0) log("GPS jumped " + Math.round(g.jumpedM) + " m");
                if ((before == Geofence.WAIT || g.jumpedM >= 0) && g.state != before) {
                    log("start " + Math.round(g.dist) + " m from home -> " + (g.state == Geofence.HOME ? "home" : "away"));
                }
                if (action != Geofence.NONE) {
                    String what = Door.name(action);
                    log((action == Geofence.CLOSE ? "leaving" : "returning") + ": " + Math.round(g.dist) + " m, "
                            + fmt1(g.speed) + " m/s -> " + what.toUpperCase(Locale.US));
                    status.set(action == Geofence.CLOSE ? "Closing the door." : "Opening the door.", true, now);
                    Door.Result r = Door.fire(action, c);
                    log(what + " -> " + r.why);
                    long after = mono();
                    g.result(action, r.ok, r.why, after);
                    status.set(g.status(c), true, after);
                } else {
                    status.set(g.status(c), false, now);
                }
                note = "dist=" + Math.round(g.dist) + "m speed=" + fmt1(g.speed) + " state=" + g.state
                        + " traveled=" + Math.round(g.traveled);
                sleep = g.pollMs(c);
            } else {
                note = bad;
                if (now - lastGoodFix >= NO_FIX_STATUS_MS) {
                    status.set("No GPS fix (" + bad + "). Waiting for one.", false, now);
                }
                sleep = 2000;
            }
            if (!note.startsWith("dist=") && !note.equals(lastNote)) log(note);
            lastNote = note;
            sleep(sleep);
        }
    }

    // ---- the buttons ------------------------------------------------------------------------------

    /** First line: one sentence for under the Test button. Then the details. */
    static void test() {
        zone();
        Config c = new Config(Settings.load());
        Gps.Fix f = Gps.now();
        String gps;
        if (f == null) {
            gps = "No GPS position yet.";
        } else if (f.ageMs > MAX_FIX_AGE_MS) {
            gps = "The GPS position is " + f.ageMs / 1000 + " s old.";
        } else if (!c.homeSet()) {
            gps = "GPS is working; home is not set.";
        } else {
            gps = "GPS is working, " + Math.round(Gps.distanceM(f.lat, f.lon, c.lat, c.lon)) + " m from home.";
        }
        String settings = Door.problem(c);
        String open = Door.probe(c.openUrl);
        String close = c.closeUrl.length() == 0 || sameServer(c.openUrl, c.closeUrl) ? null : Door.probe(c.closeUrl);
        String net;
        if (c.openUrl.length() == 0) net = "The open URL is not set.";
        else if (open.startsWith("ok") && (close == null || close.startsWith("ok"))) net = "The door service's server answers.";
        else net = "The door service's server cannot be reached: " + (open.startsWith("ok") ? close : open).substring(5) + ".";
        if (settings != null) net = "Fix the settings: " + settings + ". " + net;
        System.out.println(gps + " " + net);
        System.out.println("gps: " + (f == null ? "none. " + firstLocationLine(Gps.dumpsys()) : f.describe()));
        System.out.println("open URL server: " + open);
        if (close != null) System.out.println("close URL server: " + close);
        for (int a = 0; a < 2; a++) {
            int action = a == 0 ? Geofence.OPEN : Geofence.CLOSE;
            if (c.url(action).length() == 0) continue;
            try {
                Door.Request q = Door.request(action, c);
                StringBuilder names = new StringBuilder();
                for (int i = 0; i < q.headers.size(); i++) names.append(", ").append(q.headers.get(i)[0]);
                System.out.println(Door.name(action) + " request: " + q.method + " " + q.type
                        + (q.body == null ? "" : ", " + q.body.length + " bytes") + (q.auth == null || Http.find(q.headers, "Authorization") != null ? "" : ", basic auth")
                        + names);
            } catch (IllegalArgumentException e) {
                System.out.println(Door.name(action) + " request: " + e.getMessage());
            }
        }
    }

    static boolean sameServer(String a, String b) {
        try {
            return new java.net.URL(a).getAuthority().equalsIgnoreCase(new java.net.URL(b).getAuthority());
        } catch (Exception e) {
            return false;
        }
    }

    static int fireNow(int action) {
        Config c = new Config(Settings.load());
        Door.Result r = Door.fire(action, c);
        String what = Door.name(action);
        log("button: " + what + " -> " + r.why);
        if (r.ok) {
            System.out.println((action == Geofence.OPEN ? "Opened" : "Closed") + " (" + r.why + ").");
            return 0;
        }
        System.out.println("The " + what + " request failed: " + r.why + ".");
        return 1;
    }

    /** Waits up to 40 s for a fresh, accurate fix and makes it home. */
    static int setHome() throws InterruptedException {
        long until = mono() + 40000;
        Gps.Fix f = null;
        while (mono() < until) {
            f = Gps.now();
            if (f != null && f.ageMs >= 0 && f.ageMs <= MAX_FIX_AGE_MS && (f.acc < 0 || f.acc <= 30)) break;
            f = null;
            sleep(1000);
        }
        if (f == null) {
            System.out.println("No accurate GPS position. Try again with a clear view of the sky.");
            return 1;
        }
        String lat = Gps.fmt6(f.lat), lon = Gps.fmt6(f.lon);
        try {
            String out = run(15000, env("GARAGE_NEMESIS", "nemesis"), "setting", "set", Settings.ID,
                    "latitude", lat, "longitude", lon);
            if (lastExit != 0 && lastExit != 2) {
                System.out.println("Home could not be saved: " + lastLine(out));
                return 1;
            }
        } catch (Exception e) {
            System.out.println("Home could not be saved: " + oneLine(e));
            return 1;
        }
        log("button: home set to " + lat + "," + lon + (f.acc >= 0 ? " (acc " + Math.round(f.acc) + " m)" : ""));
        System.out.println("Home set to " + lat + ", " + lon + ".");
        return 0;
    }

    static void gps() {
        String dump = Gps.dumpsys();
        java.util.List<Gps.Fix> all = Gps.parse(dump, Gps.elapsedRealtime());
        if (all.isEmpty()) System.out.println("no Location[...] entries. " + firstLocationLine(dump));
        for (int i = 0; i < all.size(); i++) System.out.println(all.get(i).describe());
        Gps.Fix b = Gps.best(all);
        if (b != null) System.out.println("best: " + b.describe());
    }

    static String firstLocationLine(String dump) {
        if (dump.trim().length() == 0) return "(dumpsys location printed nothing)";
        String[] lines = dump.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].trim();
            if (l.indexOf("Location[") >= 0 || l.toLowerCase(Locale.US).indexOf("last known") >= 0) {
                return l.length() > 140 ? l.substring(0, 140) : l;
            }
        }
        String l = lines[0].trim();
        return l.length() > 140 ? l.substring(0, 140) : l;
    }

    // ---- helpers ----------------------------------------------------------------------------------

    static final String VERSION = "1.0.1";

    static String env(String k, String def) {
        String v = System.getenv(k);
        return v == null || v.length() == 0 ? def : v;
    }

    static String home() {
        return env("GARAGE_HOME", "/data/nemesis/apps/" + Settings.ID);
    }

    static long mono() {
        return System.nanoTime() / 1000000L;
    }

    static void sleep(long ms) throws InterruptedException {
        Thread.sleep(Math.max(100, ms));
    }

    /** Where log lines go: stdout for the services (their log), stderr for buttons (buttons.log). */
    static java.io.PrintStream logOut = System.out;

    static void log(String m) {
        String t = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        logOut.println(t + " " + m);
        logOut.flush();
    }

    static int lastExit;

    /** Runs a command, returns what it printed (stdout and stderr), and sets lastExit. */
    static String run(final long timeoutMs, String... cmd) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        final Process p = pb.start();
        Thread killer = new Thread() {
            public void run() {
                try {
                    Thread.sleep(timeoutMs);
                    p.destroy();
                } catch (InterruptedException ignored) {
                }
            }
        };
        killer.setDaemon(true);
        killer.start();
        try {
            p.getOutputStream().close();
            String out = readAll(p.getInputStream());
            lastExit = p.waitFor();
            return out;
        } finally {
            killer.interrupt();
        }
    }

    static String lastLine(String out) {
        String[] lines = out.trim().split("\n");
        return lines.length == 0 ? "" : lines[lines.length - 1].trim();
    }

    static String readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString("UTF-8");
        } finally {
            in.close();
        }
    }

    static String oneLine(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        String m = root.getClass().getSimpleName() + (root.getMessage() == null ? "" : ": " + root.getMessage());
        m = m.replace('\n', ' ').replace('\r', ' ');
        return m.length() > 110 ? m.substring(0, 110) : m;
    }

    static String fmt1(double v) {
        return v < 0 ? "?" : String.valueOf(Math.round(v * 10) / 10.0);
    }

    static int uid() {
        try {
            Class<?> c = Class.forName("android.os.Process");
            return ((Integer) c.getMethod("myUid").invoke(null)).intValue();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** The unit's time zone, for the times in the status line. */
    static void zone() {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            String tz = (String) c.getMethod("get", String.class).invoke(null, "persist.sys.timezone");
            if (tz != null && tz.length() > 0) {
                Geofence.zone = TimeZone.getTimeZone(tz);
                return;
            }
        } catch (Throwable ignored) {
        }
        Geofence.zone = TimeZone.getDefault();
    }

    // ---- entry ------------------------------------------------------------------------------------

    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0] : "test";
        int rc = 0;
        if (cmd.equals("daemon")) {
            daemon();                  // a service: a crash is logged and NEMESIS starts it again
        } else if (cmd.equals("keepgps")) {
            GpsKeeper.run();
        } else {
            // a button: NEMESIS shows the first line it prints, so only sentences go to stdout
            logOut = System.err;
            try {
                rc = command(cmd, args);
            } catch (Throwable t) {
                System.out.println("Something went wrong: " + oneLine(t) + ".");
                t.printStackTrace();
                rc = 1;
            }
        }
        System.out.flush();
        System.exit(rc);
    }

    static int command(String cmd, String[] args) throws Exception {
        if (cmd.equals("gps")) {
            gps();
            return 0;
        }
        if (cmd.equals("probe") && args.length > 1) {    // run.sh probe https://server/ : DNS, route, TLS
            for (int i = 1; i < args.length; i++) System.out.println(args[i] + " " + Door.probe(args[i]));
            return 0;
        }
        if (cmd.equals("open")) return fireNow(Geofence.OPEN);
        if (cmd.equals("close")) return fireNow(Geofence.CLOSE);
        if (cmd.equals("sethome")) return setHome();
        if (cmd.equals("test")) {
            test();
            return 0;
        }
        System.out.println("usage: run.sh daemon|keepgps|test|open|close|sethome|gps|probe URL...");
        return 2;
    }
}
