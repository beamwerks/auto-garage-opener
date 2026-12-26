package com.beamwerks.garage;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SNIMatcher;
import javax.net.ssl.SNIServerName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.StandardConstants;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * Host tests, no framework: java -cp ... com.beamwerks.garage.Tests <fixtures dir>
 * (build.py test runs them, with GARAGE_ROOTS pointing at package/roots.pem).
 */
public final class Tests {

    static int checks, failures;
    static String section = "";

    static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL [" + section + "] " + what);
        }
    }

    static void eq(Object want, Object got, String what) {
        boolean same = want == null ? got == null : want.equals(got);
        check(same, what + ": want <" + want + "> got <" + got + ">");
    }

    static void near(double want, double got, double tol, String what) {
        check(Math.abs(want - got) <= tol, what + ": want " + want + " +-" + tol + " got " + got);
    }

    public static void main(String[] args) throws Exception {
        File fixtures = new File(args.length > 0 ? args[0] : "test/fixtures");
        Geofence.zone = java.util.TimeZone.getTimeZone("UTC");
        dumpsys(fixtures);
        geometry();
        settings();
        commute();
        approachAndSlowRoll();
        farStart();
        closeRetry();
        closeGiveUp();
        returnBeforeClose();
        lateCloseKeepsTrip();
        openRetryAndGiveUp();
        driveBy();
        parkedDrift();
        jumps();
        polling();
        status();
        door();
        http();
        requests();
        json();
        names();
        tls();
        roots();
        System.out.println(checks + " checks, " + failures + " failed");
        System.exit(failures == 0 ? 0 : 1);
    }

    // ---- GPS ------------------------------------------------------------------------------------

    static String read(File f) throws Exception {
        return Main.readAll(new java.io.FileInputStream(f));
    }

    static void dumpsys(File dir) throws Exception {
        section = "dumpsys";
        long etGps = Gps.parseDuration("+2h13m42s120ms");
        eq(Long.valueOf(8022120L), Long.valueOf(etGps), "et duration");
        eq(Long.valueOf(93784567L), Long.valueOf(Gps.parseDuration("+1d2h3m4s567ms")), "day duration");
        eq(Long.valueOf(-1L), Long.valueOf(Gps.parseDuration("?!?")), "unknown duration");

        for (String name : new String[] { "dumpsys-44.txt", "dumpsys-44-comma.txt" }) {
            List<Gps.Fix> all = Gps.parse(read(new File(dir, name)), etGps + 1500);
            eq(Integer.valueOf(6), Integer.valueOf(all.size()), name + " entries");
            Gps.Fix b = Gps.best(all);
            check(b != null, name + " has a best fix");
            if (b == null) continue;
            eq("gps", b.provider, name + " provider");
            near(37.421998, b.lat, 1e-9, name + " lat");
            near(-122.084, b.lon, 1e-9, name + " lon");
            near(8, b.acc, 1e-9, name + " acc");
            near(13.4, b.vel, 1e-9, name + " vel");
            eq(Long.valueOf(etGps), Long.valueOf(b.etMs), name + " et");
            eq(Long.valueOf(1500), Long.valueOf(b.ageMs), name + " age");
        }

        List<Gps.Fix> na = Gps.parse(read(new File(dir, "dumpsys-noacc.txt")), 5000);
        eq(Integer.valueOf(1), Integer.valueOf(na.size()), "no-accuracy entry");
        Gps.Fix f = na.get(0);
        near(-33.86882, f.lat, 1e-9, "southern lat");
        near(151.20929, f.lon, 1e-9, "eastern lon");
        near(-1, f.acc, 0, "acc unknown");
        near(-1, f.vel, 0, "vel unknown");
        eq(Long.valueOf(-1), Long.valueOf(f.etMs), "et unknown");
        eq(Long.valueOf(-1), Long.valueOf(f.ageMs), "age unknown");

        List<Gps.Fix> none = Gps.parse(read(new File(dir, "dumpsys-none.txt")), 5000);
        eq(Integer.valueOf(0), Integer.valueOf(none.size()), "no locations");
        check(Gps.best(none) == null, "no best fix");
        eq(Integer.valueOf(0), Integer.valueOf(Gps.parse("Location[gps 0.000000,0.000000 acc=5 et=+1s0ms]", 0).size()),
                "0,0 is not a position");
        // only the network knows where it is: better than nothing
        Gps.Fix net = Gps.best(Gps.parse("Location[network 1.500000,2.500000 acc=40 et=+9s0ms]", 10000));
        check(net != null && net.provider.equals("network"), "network fallback");
    }

    static void geometry() {
        section = "geometry";
        near(111300, Gps.distanceM(41, -105, 40, -105), 1e-6, "a degree of latitude, as the Garmin field counts it");
        near(0, Gps.distanceM(40, -105, 40, -105), 1e-9, "same place");
        eq("40.000001", Gps.fmt6(40.0000011), "fmt6");
        eq("-105.123457", Gps.fmt6(-105.1234567), "fmt6 negative");
    }

    // ---- settings -------------------------------------------------------------------------------

    static File temp(String text) throws Exception {
        File f = File.createTempFile("garage", ".settings");
        f.deleteOnExit();
        OutputStream o = new FileOutputStream(f);
        o.write(text.getBytes("UTF-8"));
        o.close();
        return f;
    }

    static void settings() throws Exception {
        section = "settings";
        Config none = new Config(Settings.load(new File("does/not/exist")));
        check(none.enabled, "on by default");
        near(75, none.openD, 0, "Garmin open distance default");
        near(10, none.closeD, 0, "Garmin close distance default");
        check(!none.homeSet(), "no home");
        check(!none.urlsSet(), "no URLs");

        Config garminDefaults = new Config(Settings.load(temp("latitude=1\nlongitude=1\n")));
        check(!garminDefaults.homeSet(), "the Garmin field's 1,1 means not set");

        Config c = new Config(Settings.load(temp(
                "# NEMESIS settings\n"
                + "enabled=0\n"
                + "latitude=40,0150\n"
                + "longitude= -105.2705 \n"
                + "opendistance=120\n"
                + "closedistance=\n"
                + "openurl=https://example.invalid/hook?door=1&a=b=c\n"
                + "openurl=https://second.invalid/\n"
                + "closeurl=https://example.invalid/close\n"
                + "username=me\n"
                + "password= sp ace \n"
                + "status=Home.\n")));
        check(!c.enabled, "enabled=0");
        near(40.015, c.lat, 1e-9, "decimal comma");
        near(-105.2705, c.lon, 1e-9, "spaces around a number");
        check(c.homeSet(), "home set");
        near(120, c.openD, 0, "open distance");
        near(10, c.closeD, 0, "empty close distance uses the default");
        eq("https://example.invalid/hook?door=1&a=b=c", c.openUrl, "split at the first =, first line wins");
        eq(" sp ace ", c.pass, "password as entered");
        eq("me", c.user, "username");
        check(c.urlsSet(), "URLs set");
        eq("40.015,-105.2705", c.homeKey(), "home key");
    }

    // ---- the geofence ---------------------------------------------------------------------------

    static Config cfg(String extra) throws Exception {
        return new Config(Settings.load(temp("latitude=40.0\nlongitude=-105.0\nopendistance=75\nclosedistance=10\n"
                + "openurl=http://x.invalid/open\ncloseurl=http://x.invalid/close\n" + extra)));
    }

    /** A car on a straight road through home (north is +), one fix a second unless told otherwise. */
    static final class Drive {
        final Geofence g = new Geofence();
        final Config c;
        long now = 1000000, et = 5000000;
        double pos, east;
        int last = Geofence.NONE;
        int opens, closes;
        double actionAt = Double.NaN;
        final Random r = new Random(7);

        Drive(Config c, double start) {
            this.c = c;
            this.pos = start;
        }

        int at(double north, double eastM, double vel, long dt) {
            now += dt;
            et += dt;
            Gps.Fix f = new Gps.Fix();
            f.provider = "gps";
            f.lat = c.lat + north / 111300.0;
            f.lon = c.lon + eastM / (111300.0 * Math.cos(Math.toRadians(c.lat + north / 222600.0)));
            f.vel = vel;
            f.acc = 8;
            f.etMs = et;
            f.ageMs = 0;
            last = g.step(f, now, c);
            if (last == Geofence.OPEN) opens++;
            if (last == Geofence.CLOSE) closes++;
            if (last != Geofence.NONE) actionAt = g.dist;
            return last;
        }

        int fix(double vel) {
            return at(pos, east, vel, 1000);
        }

        /** Drives to `to` at `v` m/s; stops at the first request and returns it, or NONE on arrival. */
        int drive(double to, double v) {
            while (Math.abs(to - pos) > 1e-9) {
                double step = Math.min(v, Math.abs(to - pos));
                pos += Math.signum(to - pos) * step;
                int a = fix(v);
                if (a != Geofence.NONE) return a;
            }
            return Geofence.NONE;
        }

        /** Parked: GPS wanders a little around the car, the way a real fix does. */
        int park(int seconds, boolean speedKnown) {
            double dn = 0, de = 0;
            for (int i = 0; i < seconds; i++) {
                dn = Math.max(-6, Math.min(6, dn + r.nextGaussian() * 0.7));
                de = Math.max(-6, Math.min(6, de + r.nextGaussian() * 0.7));
                int a = at(pos + dn, east + de, speedKnown ? Math.abs(r.nextGaussian() * 0.2) : -1, 1000);
                if (a != Geofence.NONE) return a;
            }
            return Geofence.NONE;
        }

        void answer(boolean ok, String why) {
            g.result(last, ok, why, now);
        }
    }

    static String name(int a) {
        return a == Geofence.OPEN ? "OPEN" : a == Geofence.CLOSE ? "CLOSE" : "NONE";
    }

    static void act(int want, int got, String what) {
        eq(name(want), name(got), what);
    }

    static void commute() throws Exception {
        section = "commute";
        Drive d = new Drive(cfg(""), 5);
        eq("Waiting for a GPS fix.", d.g.status(d.c), "status before a fix");
        act(Geofence.NONE, d.fix(0), "first fix");
        eq(Integer.valueOf(Geofence.HOME), Integer.valueOf(d.g.state), "starts in the garage: home");
        eq("Home. Closes the door when you drive away.", d.g.status(d.c), "status at home");
        act(Geofence.NONE, d.park(120, true), "parked, engine running");

        act(Geofence.CLOSE, d.drive(5000, 8), "pulling away closes");
        check(d.actionAt > 10 && d.actionAt < 30, "closes 10-30 m out, at " + Math.round(d.actionAt) + " m");
        d.answer(true, "HTTP 200");
        eq(Integer.valueOf(Geofence.AWAY), Integer.valueOf(d.g.state), "away after the close");
        check(d.g.status(d.c).startsWith("Closed the door at "), "status after close: " + d.g.status(d.c));

        act(Geofence.NONE, d.drive(5000, 20), "driving out");
        act(Geofence.NONE, d.park(600, true), "parked at work");
        act(Geofence.OPEN, d.drive(0, 15), "coming home opens");
        check(d.actionAt < 75 && d.actionAt > 55, "opens inside 75 m, at " + Math.round(d.actionAt) + " m");
        d.answer(true, "HTTP 200");
        eq(Integer.valueOf(Geofence.HOME), Integer.valueOf(d.g.state), "home after the open");
        check(d.g.status(d.c).startsWith("Opened the door at "), "status after open");

        act(Geofence.NONE, d.drive(4, 4), "pulling into the garage");
        act(Geofence.NONE, d.park(30, true), "parked");
        act(Geofence.CLOSE, d.drive(5000, 8), "the next trip closes again");
        eq(Integer.valueOf(2), Integer.valueOf(d.closes), "two closes");
        eq(Integer.valueOf(1), Integer.valueOf(d.opens), "one open");
    }

    static void approachAndSlowRoll() throws Exception {
        section = "approach";
        Drive d = new Drive(cfg(""), 140);
        d.fix(0);
        eq(Integer.valueOf(Geofence.HOME), Integer.valueOf(d.g.state), "a start 140 m out is home");
        act(Geofence.NONE, d.drive(30, 8), "driving up the street toward the garage never closes");
        act(Geofence.NONE, d.park(20, true), "waiting at the curb");
        act(Geofence.NONE, d.drive(150, 2), "rolling away at 2 m/s does not close");
        act(Geofence.CLOSE, d.drive(1000, 10), "driving off does");
    }

    static void farStart() throws Exception {
        section = "far start";
        Drive d = new Drive(cfg(""), 2000);
        d.fix(0);
        eq(Integer.valueOf(Geofence.AWAY), Integer.valueOf(d.g.state), "a start 2 km out is away");
        eq("Away. Opens the door when you come back.", d.g.status(d.c), "status away");
        act(Geofence.OPEN, d.drive(0, 20), "driving home opens");

        Drive s = new Drive(cfg(""), 400);
        s.fix(0);
        eq(Integer.valueOf(Geofence.AWAY), Integer.valueOf(s.g.state), "a start 400 m out is away");
        act(Geofence.NONE, s.drive(0, 10), "less than 500 m driven: no open (the Garmin rule)");
    }

    static void closeRetry() throws Exception {
        section = "close retry";
        Drive d = new Drive(cfg(""), 3);
        d.fix(0);
        act(Geofence.CLOSE, d.drive(9000, 10), "leave");
        long first = d.now;
        d.answer(false, "HTTP 503");
        eq("Could not close the door yet (HTTP 503). Trying again.", d.g.status(d.c), "status while retrying");
        act(Geofence.CLOSE, d.drive(9000, 10), "tried again");
        check(d.now - first >= Geofence.CLOSE_RETRY_MS && d.now - first <= Geofence.CLOSE_RETRY_MS + 1000,
                "after 15 s, not " + (d.now - first) + " ms");
        d.answer(true, "HTTP 200");
        eq(Integer.valueOf(Geofence.AWAY), Integer.valueOf(d.g.state), "away once it went through");
    }

    static void closeGiveUp() throws Exception {
        section = "close give up";
        Drive d = new Drive(cfg(""), 3);
        d.fix(0);
        int tries = 0;
        while (d.drive(20000, 15) == Geofence.CLOSE) {
            tries++;
            d.answer(false, "HTTP 503");
        }
        check(tries >= 38 && tries <= 42, "about 40 tries in 10 minutes, made " + tries);
        eq(Integer.valueOf(Geofence.AWAY), Integer.valueOf(d.g.state), "gives up as away");
        eq("Could not close the door when you left (HTTP 503). Opens it when you come back.", d.g.status(d.c),
                "status after giving up");
        act(Geofence.OPEN, d.drive(0, 20), "still opens on the way home");
        d.answer(true, "HTTP 200");
        check(d.g.status(d.c).startsWith("Opened the door at "), "a good open clears it");
    }

    static void returnBeforeClose() throws Exception {
        section = "return before close";
        Drive d = new Drive(cfg(""), 3);
        d.fix(0);
        act(Geofence.CLOSE, d.drive(400, 8), "leave");
        d.answer(false, "UnknownHostException: x.invalid");
        int tries = 1;
        while (d.drive(400, 8) == Geofence.CLOSE) {
            tries++;
            d.answer(false, "UnknownHostException: x.invalid");
        }
        boolean closedOnTheWayBack = false;
        double lastTryAt = -1;
        int a;
        while ((a = d.drive(4, 8)) != Geofence.NONE) {
            if (a == Geofence.CLOSE && d.g.traveled >= Geofence.ARM_TRAVEL_M) closedOnTheWayBack = true;
            lastTryAt = d.g.dist;
            d.answer(false, "UnknownHostException: x.invalid");
        }
        check(!closedOnTheWayBack, "no close try once it has driven 500 m and is coming back"
                + (lastTryAt >= 0 ? " (last at " + Math.round(lastTryAt) + " m)" : ""));
        eq(Integer.valueOf(Geofence.HOME), Integer.valueOf(d.g.state), "home");
        eq("Home. The door could not be closed on the last trip (UnknownHostException: x.invalid). Closes it when you drive away.",
                d.g.status(d.c), "status");
        act(Geofence.NONE, d.park(30, true), "parked");
        act(Geofence.CLOSE, d.drive(3000, 10), "the next departure tries again");
    }

    static void lateCloseKeepsTrip() throws Exception {
        section = "late close";
        Drive d = new Drive(cfg(""), 3);
        d.fix(0);
        int a;
        // 8 m/s and a try every 15 s: 21 m, 141, 261, 381 fail; the one at ~500 m goes through
        while ((a = d.drive(2000, 8)) == Geofence.CLOSE) {
            boolean ok = d.pos >= 400;
            d.answer(ok, ok ? "HTTP 200" : "SocketTimeoutException");
            if (ok) break;
        }
        check(a == Geofence.CLOSE, "the loop ended on a close");
        eq(Integer.valueOf(Geofence.AWAY), Integer.valueOf(d.g.state), "a close that got through ~500 m out");
        check(d.g.traveled < 2 * Geofence.ARM_TRAVEL_M, "only ~500 m driven: " + Math.round(d.g.traveled));
        act(Geofence.OPEN, d.drive(0, 10), "the way back still opens: the trip counts from the departure");
    }

    static void openRetryAndGiveUp() throws Exception {
        section = "open retry";
        Drive d = new Drive(cfg(""), 3000);
        d.fix(0);
        act(Geofence.OPEN, d.drive(0, 15), "coming home");
        long first = d.now;
        d.answer(false, "ConnectException: refused");
        eq("Could not open the door yet (ConnectException: refused). Trying again.", d.g.status(d.c), "status");
        act(Geofence.OPEN, d.drive(15, 5), "tried again while slowing down");
        check(d.now - first >= Geofence.OPEN_RETRY_MS && d.now - first <= Geofence.OPEN_RETRY_MS + 1000,
                "after 5 s, not " + (d.now - first) + " ms");
        d.answer(false, "ConnectException: refused");
        act(Geofence.OPEN, d.park(30, true), "and again while waiting at the door");
        d.answer(true, "HTTP 200");
        eq(Integer.valueOf(Geofence.HOME), Integer.valueOf(d.g.state), "home");

        section = "open give up";
        Drive g = new Drive(cfg(""), 3000);
        g.fix(0);
        act(Geofence.OPEN, g.drive(0, 15), "coming home");
        g.answer(false, "HTTP 401");
        g.drive(10, 5);
        int tries = 1;
        for (int i = 0; i < 300; i++) {
            if (g.fix(0) == Geofence.OPEN) {
                tries++;
                g.answer(false, "HTTP 401");
            }
        }
        check(tries >= 30 && tries <= 40, "about 36 tries in 3 minutes, made " + tries);
        eq(Integer.valueOf(Geofence.HOME), Integer.valueOf(g.g.state), "gives up as home");
        eq("Home, but the door could not be opened (HTTP 401). Closes it when you drive away.", g.g.status(g.c), "status");
        act(Geofence.CLOSE, g.drive(3000, 10), "the next departure closes");
    }

    static void driveBy() throws Exception {
        section = "drive by";
        Drive d = new Drive(cfg(""), 3000);
        d.fix(0);
        act(Geofence.OPEN, d.drive(-3000, 15), "passing home opens (as the Garmin field does)");
        d.answer(true, "HTTP 200");
        long opened = d.now;
        act(Geofence.CLOSE, d.drive(-3000, 15), "and closes again once past");
        check(d.now - opened >= Geofence.COOLDOWN_MS, "not within a minute of the open");
    }

    static void parkedDrift() throws Exception {
        section = "parked drift";
        Drive a = new Drive(cfg(""), 4);
        a.fix(0);
        act(Geofence.NONE, a.park(3600, true), "an hour parked, with GPS speed");
        Drive b = new Drive(cfg(""), 4);
        b.fix(-1);
        act(Geofence.NONE, b.park(3600, false), "an hour parked, speed worked out from positions");
        Drive c = new Drive(cfg(""), 4);
        c.fix(-1);
        int got = Geofence.NONE;
        for (int i = 0; i < 60 && got == Geofence.NONE; i++) {
            c.pos += 10;
            got = c.at(c.pos, 0, -1, 1000);
        }
        act(Geofence.CLOSE, got, "no GPS speed: still closes when driving off");
        check(c.actionAt > 30 && c.actionAt < 40, "three fixes out (34 m), at " + Math.round(c.actionAt) + " m");

        // multipath: the fix hops 8 m out, 4 m more, then back; no speed to tell it is parked
        Drive j = new Drive(cfg(""), 4);
        j.fix(-1);
        double[] hops = { 12, 16, 6, 4, 13, 17, 5, 4 };
        int jumped = Geofence.NONE;
        for (int k = 0; k < 40 && jumped == Geofence.NONE; k++) jumped = j.at(hops[k % hops.length], 0, -1, 1000);
        act(Geofence.NONE, jumped, "GPS hops while parked, no speed: no close");
    }

    static void jumps() throws Exception {
        section = "jumps";
        // the emulator's case: the first fix is a default far away, then the real one at home, moving
        Drive d = new Drive(cfg(""), 1558000);
        d.fix(0);
        eq(Integer.valueOf(Geofence.AWAY), Integer.valueOf(d.g.state), "a bogus far first fix: away");
        d.pos = 3;
        act(Geofence.NONE, d.at(3, 0, 10, 15000), "1558 km in 15 s at 10 m/s is no trip home");
        check(d.g.jumpedM > 1000000, "the jump is reported: " + d.g.jumpedM);
        eq(Integer.valueOf(Geofence.HOME), Integer.valueOf(d.g.state), "and it decides again: home");
        check(d.g.traveled < 1, "no distance counted");
        act(Geofence.NONE, d.park(10, true), "parked");
        act(Geofence.CLOSE, d.drive(1000, 8), "so the real departure closes");

        // a glitch on the way out does not open the door
        Drive t = new Drive(cfg(""), 3);
        t.fix(0);
        act(Geofence.CLOSE, t.drive(3000, 15), "leave");
        t.answer(true, "HTTP 200");
        act(Geofence.NONE, t.at(5, 0, 15, 1000), "glitch to home and back, at speed");
        act(Geofence.NONE, t.at(t.pos + 15, 0, 15, 1000), "back on the road");
        act(Geofence.NONE, t.drive(5000, 15), "drives on");
        act(Geofence.OPEN, t.drive(0, 15), "the real return opens");

        // a jump does not drop a close that is under way
        Drive c = new Drive(cfg(""), 3);
        c.fix(0);
        act(Geofence.CLOSE, c.drive(300, 8), "leave");
        c.answer(false, "HTTP 503");
        c.at(c.pos + 5000, 0, 8, 1000);
        check(c.g.closing(), "still closing after a jump");
        c.at(c.pos + 8, 0, 8, 1000);
        act(Geofence.CLOSE, c.drive(3000, 8), "and tries again");

        // jitter is not a jump
        Drive j = new Drive(cfg(""), 3);
        j.fix(0);
        j.at(30, 0, 0, 1000);
        check(j.g.jumpedM < 0, "27 m in a second is GPS noise, not a jump");
    }

    static void polling() throws Exception {
        section = "polling";
        Drive d = new Drive(cfg(""), 3000);
        d.fix(0);
        eq(Long.valueOf(15000), Long.valueOf(d.g.pollMs(d.c)), "3 km out");
        d.pos = 500;
        d.fix(15);
        long mid = d.g.pollMs(d.c);
        check(mid > 1000 && mid < 15000 && mid <= (long) ((500 - 75 - 0) / 40.0 * 1000), "500 m out: " + mid);
        d.pos = 300;
        d.fix(15);
        eq(Long.valueOf(1000), Long.valueOf(d.g.pollMs(d.c)), "300 m out");
        Drive h = new Drive(cfg(""), 5);
        h.fix(0);
        eq(Long.valueOf(1000), Long.valueOf(h.g.pollMs(h.c)), "at home");
    }

    // ---- status line ----------------------------------------------------------------------------

    static void status() {
        section = "status";
        final List<String> writes = new ArrayList<String>();
        final boolean[] fail = { false };
        Status s = new Status() {
            boolean write(String text) {
                writes.add(text);
                return !fail[0];
            }
        };
        s.set("A", false, 0);
        s.set("A", false, 4999);
        eq(Integer.valueOf(0), Integer.valueOf(writes.size()), "not before 5 s");
        s.set("A", false, 5000);
        eq("[A]", writes.toString(), "after 5 s");
        s.set("B", true, 5001);
        eq("[A, B]", writes.toString(), "a door event at once");
        s.set("B", true, 9000);
        eq(Integer.valueOf(2), Integer.valueOf(writes.size()), "the same text is not written again");
        s.set("C", false, 10000);
        s.set("B", false, 12000);
        s.set("C", false, 13000);
        s.set("C", false, 17999);
        eq(Integer.valueOf(2), Integer.valueOf(writes.size()), "flapping does not write");
        fail[0] = true;
        s.set("D", true, 20000);
        s.set("D", true, 21000);
        s.set("D", true, 79999);
        eq(Integer.valueOf(3), Integer.valueOf(writes.size()), "a failed write waits a minute");
        fail[0] = false;
        s.set("D", true, 80000);
        eq(Integer.valueOf(4), Integer.valueOf(writes.size()), "then tries again");
        s.set("D", true, 80001);
        eq(Integer.valueOf(4), Integer.valueOf(writes.size()), "and stops once it went through");
    }

    // ---- HTTP -----------------------------------------------------------------------------------

    static final class Seen {
        String method, path, auth, type, body;
    }

    static void door() throws Exception {
        section = "door";
        final Map<String, Seen> seen = new HashMap<String, Seen>();
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/", new HttpHandler() {
            public void handle(HttpExchange x) throws java.io.IOException {
                Seen s = new Seen();
                s.method = x.getRequestMethod();
                s.path = x.getRequestURI().toString();
                s.auth = x.getRequestHeaders().getFirst("Authorization");
                s.type = x.getRequestHeaders().getFirst("Content-Type");
                s.body = Main.readAll(x.getRequestBody());
                synchronized (seen) {
                    seen.put(x.getRequestURI().getPath(), s);
                }
                int code = s.path.startsWith("/deny") ? 401 : s.path.startsWith("/close") ? 204 : 200;
                byte[] b = "ok".getBytes("UTF-8");
                boolean empty = code == 204 || s.method.equals("HEAD");
                x.sendResponseHeaders(code, empty ? -1 : b.length);
                if (!empty) x.getResponseBody().write(b);
                x.close();
            }
        });
        srv.start();
        String base = "http://127.0.0.1:" + srv.getAddress().getPort();
        try {
            Config c = new Config(Settings.load(temp("openurl=" + base + "/open?door=1\n"
                    + "closeurl=" + base + "/close\n"
                    + "closebody=door=close&code=a b&broken&=x&k=v=w\n"
                    + "username=me\npassword=p:w \n")));
            Door.Result r = Door.fire(Geofence.OPEN, c);
            check(r.ok, "open ok: " + r.why);
            eq(Integer.valueOf(200), Integer.valueOf(r.code), "open code");
            Seen o = seen.get("/open");
            check(o != null, "open arrived");
            if (o != null) {
                eq("GET", o.method, "no body: GET");
                eq("/open?door=1", o.path, "query kept");
                eq("Basic " + java.util.Base64.getEncoder().encodeToString("me:p:w ".getBytes("UTF-8")), o.auth, "basic auth");
                eq("", o.body, "GET has no body");
            }
            r = Door.fire(Geofence.CLOSE, c);
            check(r.ok, "close ok: " + r.why);
            eq(Integer.valueOf(204), Integer.valueOf(r.code), "close code");
            Seen cl = seen.get("/close");
            check(cl != null, "close arrived");
            if (cl != null) {
                eq("POST", cl.method, "a body: POST");
                eq("application/x-www-form-urlencoded", cl.type, "form content type");
                eq("door=close&code=a+b", cl.body, "Garmin pairs, form-encoded");
            }

            Config deny = new Config(Settings.load(temp("openurl=" + base + "/deny\ncloseurl=" + base + "/deny\n")));
            r = Door.fire(Geofence.OPEN, deny);
            check(!r.ok, "401 is a failure");
            eq("HTTP 401", r.why, "401 reason");
            Seen dn = seen.get("/deny");
            check(dn != null && dn.auth == null, "no username: no Authorization header");

            Config gone = new Config(Settings.load(temp("openurl=http://127.0.0.1:1/open\ncloseurl=\n")));
            r = Door.fire(Geofence.OPEN, gone);
            check(!r.ok && r.code == -1, "nothing listening: failure");
            check(r.why.indexOf("ConnectException") >= 0, "says why: " + r.why);
            r = Door.fire(Geofence.CLOSE, gone);
            eq("no close URL is set", r.why, "no URL");
            check(Door.probe(base + "/anything").startsWith("ok (HTTP "), "probe: " + Door.probe(base + "/x"));
        } finally {
            srv.stop(0);
        }

        eq("a=1&b=2", Door.formBody("a=1&b=2"), "pairs");
        eq("a=1", Door.formBody("a=1&b"), "a pair without = is dropped");
        eq("", Door.formBody("a=1=2"), "a pair with two = is dropped");
        eq("k=", Door.formBody("k=&?"), "an empty value is kept, a lone word dropped");
        eq("k=a%3Fb+c%2B%C3%A9", Door.formBody("k=a?b c+\u00e9"), "values are form-encoded as UTF-8");
        Random r = new Random(1);
        for (int n = 0; n < 40; n++) {
            byte[] b = new byte[n];
            r.nextBytes(b);
            eq(java.util.Base64.getEncoder().encodeToString(b), Door.base64(b), "base64 of " + n + " bytes");
        }
    }

    static void roots() throws Exception {
        section = "roots";
        Door.RootsTrust t = new Door.RootsTrust();
        check(t.bundled != null, "roots.pem loads");
        if (t.bundled == null) return;
        X509Certificate[] all = t.bundled.getAcceptedIssuers();
        eq(Integer.valueOf(18), Integer.valueOf(all.length), "roots in roots.pem");
        boolean isrg = false;
        for (int i = 0; i < all.length; i++) {
            if (all[i].getSubjectX500Principal().getName().indexOf("CN=ISRG Root X1") >= 0) isrg = true;
        }
        check(isrg, "ISRG Root X1 (Let's Encrypt) is there");
    }

    // ---- HTTP ------------------------------------------------------------------------------------

    /** Answers each connection with the next canned reply and keeps the requests it was sent. */
    static final class Raw implements Runnable {
        final ServerSocket ss;
        final List<String> replies;
        final List<String> got = new ArrayList<String>();

        Raw(String... replies) throws Exception {
            ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
            this.replies = Arrays.asList(replies);
            Thread t = new Thread(this);
            t.setDaemon(true);
            t.start();
        }

        String base() {
            return "http://127.0.0.1:" + ss.getLocalPort();
        }

        public void run() {
            for (int i = 0; i < replies.size(); i++) {
                try {
                    Socket s = ss.accept();
                    s.setSoTimeout(5000);
                    InputStream in = s.getInputStream();
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    while (!b.toString("ISO-8859-1").endsWith("\r\n\r\n")) {
                        int c = in.read();
                        if (c < 0) break;
                        b.write(c);
                    }
                    String head = b.toString("ISO-8859-1");
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?im)^Content-Length: *(\\d+)").matcher(head);
                    int n = m.find() ? Integer.parseInt(m.group(1)) : 0;
                    for (int k = 0; k < n; k++) b.write(in.read());
                    synchronized (got) {
                        got.add(b.toString("UTF-8"));
                    }
                    s.getOutputStream().write(replies.get(i).getBytes("ISO-8859-1"));
                    s.close();
                } catch (Exception e) {
                    synchronized (got) {
                        got.add("ERROR " + e);
                    }
                }
            }
        }

        String req(int i) {
            synchronized (got) {
                return i < got.size() ? got.get(i) : "";
            }
        }

        int count() {
            synchronized (got) {
                return got.size();
            }
        }
    }

    static String failure(String method, String url) {
        try {
            return "no failure: HTTP " + Http.send(method, url, null, null, null, null);
        } catch (IOException e) {
            return Main.oneLine(e);
        }
    }

    static void http() throws Exception {
        section = "http";
        Raw r = new Raw("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 204 No Content\r\nServer: t\r\n\r\n");
        int code = Http.send("GET", r.base() + "/a b?x=\u00e9", null, Door.FORM, null, null);
        eq(Integer.valueOf(204), Integer.valueOf(code), "100 Continue is skipped");
        String q = r.req(0);
        check(q.startsWith("GET /a%20b?x=%C3%A9 HTTP/1.1\r\n"), "request line, spaces and UTF-8 encoded: " + q);
        check(q.indexOf("\r\nHost: 127.0.0.1:" + r.ss.getLocalPort() + "\r\n") > 0, "Host with the port");
        check(q.indexOf("\r\nConnection: close\r\n") > 0, "one request per connection");
        check(q.indexOf("\r\nUser-Agent: AutoGarageOpener-NEMESIS/1\r\n") > 0, "user agent");
        check(q.indexOf("Content-Length") < 0, "a GET has no Content-Length");

        r = new Raw("HTTP/1.0 200 OK\nServer: lf-only\n\n");
        eq(Integer.valueOf(200), Integer.valueOf(Http.send("HEAD", r.base() + "/", null, null, null, null)), "LF line ends");
        check(r.req(0).startsWith("HEAD / HTTP/1.1\r\n"), "HEAD");

        r = new Raw("");
        check(failure("GET", r.base() + "/").indexOf("closed the connection") >= 0, "no answer: " + failure("GET", r.base() + "/"));
        r = new Raw("SSH-2.0-OpenSSH_9\r\n");
        check(failure("GET", r.base() + "/").indexOf("not an HTTP answer") >= 0, "not HTTP");
        check(failure("GET", "ftp://127.0.0.1/").indexOf("only http and https") >= 0, "ftp refused");
        check(failure("GET", "nonsense").indexOf("not a URL") >= 0, "not a URL");
        eq("/a%0D%0AX:%20y", Http.target(new URL("http://h/a\r\nX: y")), "no header injection through the URL");
        eq("/?k=v", Http.target(new URL("http://h?k=v")), "query without a path");

        // POST + 302: GET without the body, same server keeps the password
        r = new Raw("HTTP/1.1 302 Found\r\nLocation: /dest\r\nContent-Length: 0\r\n\r\n", "HTTP/1.1 200 OK\r\n\r\n");
        code = Http.send("POST", r.base() + "/start", "a=1".getBytes("UTF-8"), Door.FORM, "Basic eA==", null);
        eq(Integer.valueOf(200), Integer.valueOf(code), "302 followed");
        check(r.req(0).startsWith("POST /start ") && r.req(0).endsWith("\r\n\r\na=1"), "POST with its body");
        check(r.req(0).indexOf("\r\nContent-Length: 3\r\n") > 0, "Content-Length");
        check(r.req(1).startsWith("GET /dest "), "302 after POST becomes GET: " + r.req(1));
        check(r.req(1).endsWith("\r\n\r\n") && r.req(1).indexOf("Content-Length") < 0, "and has no body");
        check(r.req(1).indexOf("Authorization: Basic eA==") > 0, "same server: password kept");

        // 307 keeps the method and the body
        r = new Raw("HTTP/1.1 307 Temporary Redirect\r\nlocation: " + "/again\r\n\r\n", "HTTP/1.1 201 Created\r\n\r\n");
        code = Http.send("POST", r.base() + "/x", "a=1".getBytes("UTF-8"), Door.FORM, null, null);
        eq(Integer.valueOf(201), Integer.valueOf(code), "307 followed");
        check(r.req(1).startsWith("POST /again ") && r.req(1).endsWith("\r\n\r\na=1"), "307 keeps POST and body");

        // another server: no password
        Raw other = new Raw("HTTP/1.1 200 OK\r\n\r\n");
        r = new Raw("HTTP/1.1 301 Moved\r\nLocation: " + other.base() + "/y\r\n\r\n");
        code = Http.send("GET", r.base() + "/x", null, null, "Basic eA==", null);
        eq(Integer.valueOf(200), Integer.valueOf(code), "cross-server redirect followed");
        check(r.req(0).indexOf("Authorization") > 0, "first server got the password");
        check(other.req(0).startsWith("GET /y ") && other.req(0).indexOf("Authorization") < 0,
                "the other server does not: " + other.req(0));

        // a loop ends after 5 redirects; 3xx is not a success
        String loop = "HTTP/1.1 302 Found\r\nLocation: /loop\r\n\r\n";
        r = new Raw(loop, loop, loop, loop, loop, loop, loop, loop);
        code = Http.send("GET", r.base() + "/loop", null, null, null, null);
        eq(Integer.valueOf(302), Integer.valueOf(code), "redirect loop gives up with the 302");
        eq(Integer.valueOf(6), Integer.valueOf(r.count()), "the first request and 5 redirects");
        r = new Raw("HTTP/1.1 302 Found\r\n\r\n");
        eq(Integer.valueOf(302), Integer.valueOf(Http.send("GET", r.base() + "/", null, null, null, null)), "302 without Location");
    }

    static Config conf(String text) throws Exception {
        return new Config(Settings.load(temp(text)));
    }

    static String header(String req, String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?im)^" + java.util.regex.Pattern.quote(name)
                + ": ?([^\r\n]*)").matcher(req);
        return m.find() ? m.group(1) : null;
    }

    static int countHeader(String req, String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?im)^" + java.util.regex.Pattern.quote(name) + ":")
                .matcher(req);
        int n = 0;
        while (m.find()) n++;
        return n;
    }

    static String bodyOf(String req) {
        int at = req.indexOf("\r\n\r\n");
        return at < 0 ? "" : req.substring(at + 4);
    }

    /** JSON bodies and the Extra Headers, end to end through Door.fire. */
    static void requests() throws Exception {
        section = "requests";
        String ok = "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n";

        // JSON body: POST as written, application/json, basic auth as before
        Raw r = new Raw(ok);
        String json = "{\"entity_id\": \"cover.garage_door\", \"n\": [1, 2.5e-3, true, null]}";
        Door.Result res = Door.fire(Geofence.OPEN, conf("openurl=" + r.base() + "/api/services/cover/open_cover\n"
                + "openbody=" + json + "\nusername=me\npassword=pw\n"));
        check(res.ok, "JSON open ok: " + res.why);
        String q = r.req(0);
        check(q.startsWith("POST /api/services/cover/open_cover HTTP/1.1\r\n"), "JSON is a POST: " + q);
        eq("application/json", header(q, "Content-Type"), "JSON content type");
        eq(json, bodyOf(q), "JSON sent exactly as written");
        eq(String.valueOf(json.getBytes("UTF-8").length), header(q, "Content-Length"), "JSON length");
        eq("Basic bWU6cHc=", header(q, "Authorization"), "basic auth with a JSON body");
        r = new Raw(ok);
        Door.fire(Geofence.CLOSE, conf("closeurl=" + r.base() + "/c\nclosebody=[\"close\"]\n"));
        check(r.req(0).startsWith("POST /c ") && bodyOf(r.req(0)).equals("[\"close\"]"), "a JSON array body: " + r.req(0));

        // Home Assistant style: a token in the Extra Header takes the place of basic auth
        r = new Raw(ok);
        res = Door.fire(Geofence.OPEN, conf("openurl=" + r.base() + "/o\nopenbody={\"entity_id\":\"cover.g\"}\n"
                + "username=me\npassword=pw\nheader=Authorization: Bearer abc.def-123\n"));
        check(res.ok, "bearer ok: " + res.why);
        q = r.req(0);
        eq(Integer.valueOf(1), Integer.valueOf(countHeader(q, "Authorization")), "one Authorization header");
        eq("Bearer abc.def-123", header(q, "Authorization"), "the Extra Header wins over the username");

        // any header, both slots, a GET
        r = new Raw(ok);
        res = Door.fire(Geofence.OPEN, conf("openurl=" + r.base() + "/o?x=1\nheader=X-Api-Key:   s3cr3t  \n"
                + "header2=user-agent: MyCar/2\n"));
        check(res.ok, "headers ok: " + res.why);
        q = r.req(0);
        check(q.startsWith("GET /o?x=1 "), "no body: still a GET");
        eq("s3cr3t", header(q, "X-Api-Key"), "the Extra Header, spaces trimmed");
        eq(Integer.valueOf(1), Integer.valueOf(countHeader(q, "User-Agent")), "one User-Agent");
        eq("MyCar/2", header(q, "User-Agent"), "the Second Extra Header replaces the user agent");
        eq(Door.FORM, header(q, "Content-Type"), "a GET keeps the watch's content type");

        // Content-Type in an Extra Header: the body goes as written (openHAB: ON as text/plain)
        r = new Raw(ok, ok);
        Config plain = conf("openurl=" + r.base() + "/rest/items/Garage\nopenbody=ON\ncloseurl=" + r.base() + "/c\n"
                + "header=Content-Type: text/plain\n");
        check(Door.fire(Geofence.OPEN, plain).ok, "text/plain ok");
        q = r.req(0);
        check(q.startsWith("POST /rest/items/Garage "), "a body with a Content-Type header: POST");
        eq("text/plain", header(q, "Content-Type"), "that type");
        eq(Integer.valueOf(1), Integer.valueOf(countHeader(q, "Content-Type")), "one Content-Type");
        eq("ON", bodyOf(q), "the body as written, not as form fields");
        check(Door.fire(Geofence.CLOSE, plain).ok, "text/plain close ok");
        check(r.req(1).startsWith("GET /c ") && "text/plain".equals(header(r.req(1), "Content-Type")),
                "no body: a GET with that type: " + r.req(1));
        r = new Raw(ok);
        Door.fire(Geofence.OPEN, conf("openurl=" + r.base() + "/j\nopenbody={\"a\":1}\n"
                + "header=Content-Type: application/json; charset=utf-8\n"));
        eq("application/json; charset=utf-8", header(r.req(0), "Content-Type"), "JSON with its own Content-Type");

        // the form body is unchanged for the watch's settings
        r = new Raw(ok);
        Door.fire(Geofence.OPEN, conf("openurl=" + r.base() + "/f\nopenbody=a=1&b=x y\n"));
        eq("a=1&b=x+y", bodyOf(r.req(0)), "form fields as on the watch");
        eq(Door.FORM, header(r.req(0), "Content-Type"), "form type");

        // settings that will not do: refused before anything is sent
        String[][] bad = {
            {"openbody={\"entity_id\": \u201ccover.g\u201d}", "the Open Body is not valid JSON: at character 15, a curly quote"},
            {"openbody={\"a\":1,}", "the Open Body is not valid JSON: at character 8, the character }"},
            {"openbody={\"a\":1", "the Open Body is not valid JSON: it ends too early"},
            {"header=Bearer abc", "the Extra Header must look like Name: value"},
            {"header=:abc", "the Extra Header must look like Name: value"},
            {"header=X Key: abc", "the Extra Header's name may only have"},
            {"header=X-Key : abc", "the Extra Header's name may only have"},
            {"header=Host: evil.example", "the Extra Header cannot set Host: the request sets it itself"},
            {"header=X-A: 1\nheader2=content-length: 5", "the Second Extra Header cannot set content-length"},
            {"header=Transfer-Encoding: chunked", "the Extra Header cannot set Transfer-Encoding"},
            {"header=X-Key: \u201cabc\u201d", "the Extra Header's value must be plain ASCII"},
            {"header=X-Key: a\u0001b", "the Extra Header's value must be plain ASCII"},
            {"header=X-Key: a\nheader2=x-key: b", "the two Extra Headers both set x-key"},
        };
        for (int i = 0; i < bad.length; i++) {
            Raw nobody = new Raw(ok);
            Config c = conf("openurl=" + nobody.base() + "/o\ncloseurl=" + nobody.base() + "/c\n" + bad[i][0] + "\n");
            res = Door.fire(Geofence.OPEN, c);
            check(!res.ok && res.code == -1 && res.why.startsWith(bad[i][1]), bad[i][0] + " -> " + res.why);
            String p = Door.problem(c);
            check(p != null && p.startsWith(bad[i][1]), "the Test button says so too: " + p);
            Thread.sleep(20);
            eq(Integer.valueOf(0), Integer.valueOf(nobody.count()), "nothing sent for " + bad[i][0]);
            nobody.ss.close();
        }
        check(Door.problem(conf("openurl=http://h/o\ncloseurl=http://h/c\nclosebody={\"x\":[}\n"))
                .startsWith("the Close Body is not valid JSON"), "the close body is checked too");
        check(Door.problem(conf("openurl=http://h/o\nopenbody={}\nheader=X-A: 1\nheader2=X-B:\n")) == null,
                "good settings: no problem (an empty header value is allowed)");
        check(Door.problem(conf("")) == null, "nothing set: no problem with the request");

        // a redirect to another server drops the Extra Headers with the password, keeps the type
        Raw other = new Raw(ok);
        r = new Raw("HTTP/1.1 307 Temporary Redirect\r\nLocation: " + other.base() + "/y\r\n\r\n");
        res = Door.fire(Geofence.OPEN, conf("openurl=" + r.base() + "/x\nopenbody=ON\nusername=u\n"
                + "header=Content-Type: text/plain\nheader2=X-Api-Key: k\n"));
        check(res.ok, "cross-server 307 ok: " + res.why);
        eq("k", header(r.req(0), "X-Api-Key"), "first server got the key");
        q = other.req(0);
        check(q.startsWith("POST /y ") && bodyOf(q).equals("ON"), "307 keeps POST and the body: " + q);
        eq(null, header(q, "X-Api-Key"), "the other server does not get the key");
        eq(null, header(q, "Authorization"), "nor the password");
        eq("text/plain", header(q, "Content-Type"), "but the body keeps its type");
        // the same server keeps them
        r = new Raw("HTTP/1.1 302 Found\r\nLocation: /z\r\n\r\n", ok);
        Door.fire(Geofence.OPEN, conf("openurl=" + r.base() + "/x\nheader=X-Api-Key: k\n"));
        eq("k", header(r.req(1), "X-Api-Key"), "same server: the key follows");

        // http -> https on the same host is the same server; anything else is not
        check(Http.upgrade(new URL("http://h.example/a"), new URL("https://h.example/b")), "http to https: upgrade");
        check(Http.upgrade(new URL("http://H.example:80/a"), new URL("https://h.example:443/")), "default ports spelled out");
        check(!Http.upgrade(new URL("https://h.example/"), new URL("http://h.example/")), "https to http: no");
        check(!Http.upgrade(new URL("http://h.example/"), new URL("https://other.example/")), "other host: no");
        check(!Http.upgrade(new URL("http://h.example:8123/"), new URL("https://h.example/")), "other port: no");
        check(!Http.upgrade(new URL("http://h.example/"), new URL("https://h.example:8443/")), "other https port: no");

        // a line break can never reach the wire, whoever builds the request
        List<String[]> evil = new ArrayList<String[]>();
        evil.add(new String[] {"X-A", "1\r\nHost: evil"});
        try {
            Http.request("GET", new URL("http://h/"), null, null, null, evil);
            check(false, "a header with CR LF is refused");
        } catch (IOException e) {
            check(true, "a header with CR LF is refused");
        }
    }

    static void json() {
        section = "json";
        String[] good = {
            "{}", "[]", " { } ", "{\"a\":1}", "[1,-2,3.25,-0.5e+10,1E3,0]", "{\"a\":{\"b\":[true,false,null]}}",
            "\"x\"", "\"\\u00e9\\n\\t\\\"\\\\\\/\"", "{\"entity_id\": \"cover.garage_door\"}", "[\"\u00e9\"]", "0", "-0",
        };
        for (int i = 0; i < good.length; i++) eq(null, Json.error(good[i]), "JSON " + good[i]);
        String[][] bad = {
            {"{", "it ends too early"}, {"{\"a\"}", "at character 5, the character }"},
            {"{\"a\":1,}", "at character 8, the character }"}, {"[1,]", "at character 4, the character ]"},
            {"{'a':1}", "at character 2, the character '"}, {"{\"a\":01}", "at character 7, the character 1"},
            {"{} x", "at character 4, the character x"}, {"[1 2]", "at character 4, the character 2"},
            {"{\"a\" 1}", "at character 6, the character 1"}, {"\"\\x\"", "at character 3, the character x"},
            {"\"abc", "a text in quotes has no closing quote"}, {"[1.]", "at character 4, the character ]"},
            {"[-]", "at character 3, the character ]"}, {"[1e]", "at character 4, the character ]"},
            {"tru", "at character 1, the character t"}, {"[\"a\u0001\"]", "at character 4, a control character"},
            {"[\"\\u12g4\"]", "at character 7, the character g"}, {"\u201c\u201d", "at character 1, a curly quote"},
            {"", "it ends too early"}, {"{\"a\":1}{}", "at character 8, the character {"},
        };
        for (int i = 0; i < bad.length; i++) {
            String e = Json.error(bad[i][0]);
            check(e != null && e.startsWith(bad[i][1]), "JSON " + bad[i][0] + " -> " + e);
        }
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 40; i++) deep.append('[');
        for (int i = 0; i < 40; i++) deep.append(']');
        eq("it is nested too deep", Json.error(deep.toString()), "deep nesting");
        StringBuilder ok = new StringBuilder();
        for (int i = 0; i < 30; i++) ok.append('[');
        for (int i = 0; i < 30; i++) ok.append(']');
        eq(null, Json.error(ok.toString()), "30 deep is fine");
    }

    static void names() {
        section = "names";
        check(Http.dnsMatches("a.example.com", "*.example.com"), "wildcard: one label");
        check(!Http.dnsMatches("example.com", "*.example.com"), "wildcard needs a label");
        check(!Http.dnsMatches("a.b.example.com", "*.example.com"), "wildcard covers one label only");
        check(!Http.dnsMatches("example.com", "*.com"), "*.com is too wide");
        check(!Http.dnsMatches("a.example.com", "a*.example.com"), "partial wildcards are not honoured");
        check(!Http.dnsMatches("a.example.com", "*.*.com"), "two wildcards");
        check(Http.dnsMatches("example.com", "example.com"), "exact");
        check(!Http.dnsMatches("example.com", "example.org"), "different");
        check(!Http.dnsMatches("badexample.com", "*example.com"), "suffix trick");
        eq("example.com", Http.norm("Example.COM."), "case and the root dot");
        check(Http.ipLiteral("10.0.0.1") && Http.ipLiteral("::1") && Http.ipLiteral("fe80::1"), "addresses");
        check(!Http.ipLiteral("example.com") && !Http.ipLiteral("1.2.3") && !Http.ipLiteral("10.0.0.1.example.com"),
                "names");
        check(Http.sameAddress("::1", "0:0:0:0:0:0:0:1"), "IPv6 written two ways");
        check(!Http.sameAddress("127.0.0.1", "localhost"), "a SAN address must be an address");
    }

    // ---- TLS -------------------------------------------------------------------------------------

    static File keystore(File dir, String name, String alg, String san) throws Exception {
        File ks = new File(dir, name + ".p12");
        String keytool = System.getProperty("java.home") + File.separator + "bin" + File.separator + "keytool";
        List<String> cmd = new ArrayList<String>(Arrays.asList(keytool, "-genkeypair", "-alias", "k",
                "-dname", "CN=localhost", "-ext", "SAN=" + san, "-validity", "3", "-storetype", "PKCS12",
                "-keystore", ks.getPath(), "-storepass", "secret1", "-keypass", "secret1"));
        if (alg.equals("EC")) cmd.addAll(Arrays.asList("-keyalg", "EC", "-groupname", "secp256r1", "-sigalg", "SHA256withECDSA"));
        else cmd.addAll(Arrays.asList("-keyalg", "RSA", "-keysize", "2048", "-sigalg", "SHA256withRSA"));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = Main.readAll(p.getInputStream());
        if (p.waitFor() != 0) throw new IllegalStateException("keytool: " + out);
        return ks;
    }

    static KeyStore load(File f) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        InputStream in = new FileInputStream(f);
        try {
            ks.load(in, "secret1".toCharArray());
        } finally {
            in.close();
        }
        return ks;
    }

    static X509TrustManager trusting(KeyStore server) throws Exception {
        KeyStore ts = KeyStore.getInstance("PKCS12");
        ts.load(null, null);
        ts.setCertificateEntry("t", server.getCertificate("k"));
        TrustManagerFactory f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        f.init(ts);
        for (TrustManager t : f.getTrustManagers()) if (t instanceof X509TrustManager) return (X509TrustManager) t;
        throw new IllegalStateException();
    }

    static final List<String> sni = new ArrayList<String>();

    static HttpsServer https(KeyStore ks, final String protocol, final Map<String, Seen> seen) throws Exception {
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, "secret1".toCharArray());
        final SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        HttpsServer srv = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.setHttpsConfigurator(new HttpsConfigurator(ctx) {
            public void configure(HttpsParameters hp) {
                SSLParameters sp = ctx.getDefaultSSLParameters();
                if (protocol != null) sp.setProtocols(new String[] { protocol });
                sp.setSNIMatchers(java.util.Collections.<SNIMatcher>singletonList(new SNIMatcher(StandardConstants.SNI_HOST_NAME) {
                    public boolean matches(SNIServerName n) {
                        synchronized (sni) {
                            sni.add(((SNIHostName) n).getAsciiName());
                        }
                        return true;
                    }
                }));
                hp.setSSLParameters(sp);
            }
        });
        srv.createContext("/", new HttpHandler() {
            public void handle(HttpExchange x) throws IOException {
                Seen s = new Seen();
                s.method = x.getRequestMethod();
                s.path = x.getRequestURI().toString();
                s.auth = x.getRequestHeaders().getFirst("Authorization");
                s.body = Main.readAll(x.getRequestBody());
                s.type = ((com.sun.net.httpserver.HttpsExchange) x).getSSLSession().getProtocol();
                synchronized (seen) {
                    seen.put(s.path, s);
                }
                x.sendResponseHeaders(200, -1);
                x.close();
            }
        });
        srv.start();
        return srv;
    }

    static void tls() throws Exception {
        section = "tls";
        File dir = new File(System.getProperty("java.io.tmpdir"), "garage-tls-" + System.nanoTime());
        dir.mkdirs();
        KeyStore ec = load(keystore(dir, "ec", "EC", "dns:localhost"));
        KeyStore rsa = load(keystore(dir, "rsa", "RSA", "dns:localhost,ip:127.0.0.1"));
        Map<String, Seen> seen = new HashMap<String, Seen>();

        HttpsServer s13 = https(ec, null, seen);
        HttpsServer s12 = https(rsa, "TLSv1.2", seen);
        try {
            String ecBase = "https://localhost:" + s13.getAddress().getPort();
            String rsaBase = "https://localhost:" + s12.getAddress().getPort();
            X509TrustManager ecTrust = trusting(ec), rsaTrust = trusting(rsa);

            sni.clear();
            int code = Http.send("GET", ecBase + "/open?door=1", null, Door.FORM, "Basic eA==", ecTrust);
            eq(Integer.valueOf(200), Integer.valueOf(code), "TLS 1.3, ECDSA");
            Seen o = seen.get("/open?door=1");
            check(o != null && "GET".equals(o.method) && "Basic eA==".equals(o.auth), "request arrived over TLS");
            eq("TLSv1.3", o == null ? null : o.type, "BouncyCastle speaks TLS 1.3");
            synchronized (sni) {
                eq("[localhost]", sni.toString(), "SNI sent");
            }

            code = Http.send("POST", ecBase + "/close", "door=close".getBytes("UTF-8"), Door.FORM, null, ecTrust);
            eq(Integer.valueOf(200), Integer.valueOf(code), "POST over TLS");
            Seen c = seen.get("/close");
            eq("door=close", c == null ? null : c.body, "body over TLS");

            code = Http.send("GET", rsaBase + "/r", null, null, null, rsaTrust);
            eq(Integer.valueOf(200), Integer.valueOf(code), "TLS 1.2, RSA");
            Seen rr = seen.get("/r");
            eq("TLSv1.2", rr == null ? null : rr.type, "server held to TLS 1.2");

            sni.clear();
            code = Http.send("GET", "https://127.0.0.1:" + s12.getAddress().getPort() + "/ip", null, null, null, rsaTrust);
            eq(Integer.valueOf(200), Integer.valueOf(code), "an address in the certificate");
            synchronized (sni) {
                check(sni.isEmpty(), "no SNI for an address: " + sni);
            }

            String wrong = tlsFailure("https://127.0.0.1:" + s13.getAddress().getPort() + "/", ecTrust);
            check(wrong.indexOf("not accepted") >= 0 && wrong.indexOf("is for localhost, not 127.0.0.1") >= 0,
                    "a certificate for another name is refused: " + wrong);
            check(seen.get("/") == null, "and nothing was sent");

            String other = tlsFailure(ecBase + "/", rsaTrust);
            check(other.indexOf("not accepted") >= 0, "a certificate from an unknown root is refused: " + other);

            String sys = Door.probe(ecBase + "/");
            check(sys.startsWith("FAIL the server's certificate is not accepted"), "self-signed is refused by the real trust: " + sys);

            Config cfg = new Config(Settings.load(temp("openurl=" + ecBase + "/door\ncloseurl=\n")));
            Door.Result r = Door.fire(Geofence.OPEN, cfg);
            check(!r.ok && r.why.indexOf("not accepted") >= 0, "the door is not opened through an untrusted server: " + r.why);
            check(seen.get("/door") == null, "nothing reached it");
        } finally {
            s13.stop(0);
            s12.stop(0);
            File[] fs = dir.listFiles();
            if (fs != null) for (File f : fs) f.delete();
            dir.delete();
        }
    }

    static String tlsFailure(String url, X509TrustManager trust) {
        try {
            return "no failure: HTTP " + Http.send("GET", url, null, null, null, trust);
        } catch (IOException e) {
            return Door.explain(e);
        }
    }
}
