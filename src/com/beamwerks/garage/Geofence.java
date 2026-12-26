package com.beamwerks.garage;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.TimeZone;

/**
 * The GarageField decision, made for a car. No I/O: the daemon feeds it fixes and the results of
 * the requests it asked for, so it can be tested on a PC.
 *
 * Same rules as the Garmin data field:
 *   close: not closed yet, speed over 3 m/s and farther than the close distance from home;
 *   open:  closed, driven more than 500 m since, and nearer than the open distance;
 *   a start far from home counts as "door already closed".
 * Added for a car, which drives in and out of the open radius faster than a bike and keeps
 * running between trips:
 *   - closing also needs two fixes in a row that move away from home (three when the GPS gives
 *     no speed and it is worked out from positions), so a car rolling up the street toward the
 *     garage never closes it, nor does GPS drift while parked;
 *   - a minute's pause after opening (the Garmin field paused 310 s);
 *   - a failed request is tried again (close: every 15 s for 10 minutes, open: every 5 s for
 *     3 minutes), as the car may only get online after it has left; close retries stop once the
 *     car has driven 500 m and is back within 300 m of the open distance;
 *   - after opening, the next departure closes again, so trips chain while the head unit stays on;
 *   - a fix that jumps faster than a car drives adds no distance and makes it decide home or away
 *     again from the new position, as at power-on.
 */
final class Geofence {

    static final int WAIT = -1, HOME = 0, AWAY = 1;
    static final int NONE = 0, OPEN = 1, CLOSE = 2;

    // the Garmin field's numbers
    static final double ARM_TRAVEL_M = 500;        // _distanceTraveled > 500 before it may open
    static final double MIN_SPEED = 3;             // info.currentSpeed > 3 before it may close
    // the car's
    static final double START_HOME_MIN_M = 150;    // a start within this (or the open distance) is at home
    static final long COOLDOWN_MS = 60000;
    static final long CLOSE_RETRY_MS = 15000, CLOSE_GIVE_UP_MS = 10 * 60000L;
    static final long OPEN_RETRY_MS = 5000, OPEN_GIVE_UP_MS = 3 * 60000L;
    static final double APPROACH_M = 300;          // this far outside the open distance counts as arriving
    static final double JUMP_MPS = 70;             // faster than this between two fixes is the GPS jumping

    int state = WAIT;
    double traveled;               // metres driven since the start away, or since leaving home
    double dist = -1, speed = -1;  // of the last fix
    private Gps.Fix prev;
    private long prevNow;
    private double prevDist = -1;
    private int leaveStreak;
    private long closingSince = -1, openingSince = -1;
    private long lastTry = Long.MIN_VALUE / 2, lastDoor = Long.MIN_VALUE / 2;
    int lastEvent = NONE;          // the last request that went through
    long lastEventWall;
    double jumpedM = -1;           // set by step() when the fix jumped this far; -1 otherwise
    int gaveUp = NONE;             // the request that never got through, for the status line
    String lastError;              // why the last request failed

    void reset() {
        state = WAIT;
        traveled = 0;
        dist = speed = prevDist = -1;
        prev = null;
        leaveStreak = 0;
        closingSince = openingSince = -1;
        lastError = null;
        gaveUp = NONE;
    }

    boolean closing() { return closingSince >= 0; }
    boolean opening() { return openingSince >= 0; }

    /** One fresh, accurate fix. Returns the request to make now, if any. */
    int step(Gps.Fix f, long now, Config c) {
        dist = Gps.distanceM(f.lat, f.lon, c.lat, c.lon);
        speed = f.vel;
        boolean measured = f.vel >= 0;
        boolean jump = false;
        jumpedM = -1;
        if (prev != null) {
            double seg = Gps.distanceM(f.lat, f.lon, prev.lat, prev.lon);
            long dt = (f.etMs >= 0 && prev.etMs >= 0) ? f.etMs - prev.etMs : now - prevNow;
            // a first fix far off, or a glitch: no car covered that, so it is not distance driven
            jump = seg > 2 * Math.max(f.acc, 25) && seg / (Math.max(dt, 1) / 1000.0) > JUMP_MPS;
            if (jump) jumpedM = seg;
            if (speed < 0 && dt > 0 && !jump) speed = seg / (dt / 1000.0);
            if (dt > 0 && speed >= 1.0 && !jump) traveled += seg;   // standing still adds no GPS jitter
        }
        double recede = prevDist < 0 || jump ? 0 : dist - prevDist;
        prev = f;
        prevNow = now;
        prevDist = dist;
        // decide home or away again from here, as at power-on; not while a request is under way
        if (jump && closingSince < 0 && openingSince < 0) state = WAIT;

        if (state == WAIT) {
            state = dist <= Math.max(c.openD, START_HOME_MIN_M) ? HOME : AWAY;
            traveled = 0;
            leaveStreak = 0;
            return NONE;
        }

        if (state == HOME) {
            if (closingSince >= 0) {
                if (traveled >= ARM_TRAVEL_M && dist < c.openD + APPROACH_M) {
                    // coming back before the close ever got through: never close it in front of the car
                    closingSince = -1;
                    gaveUp = CLOSE;
                    lastDoor = now;
                    return NONE;
                }
                if (now - closingSince > CLOSE_GIVE_UP_MS) {
                    closingSince = -1;
                    gaveUp = CLOSE;
                    state = AWAY;                // traveled still counts from the departure
                    return NONE;
                }
                return now - lastTry >= CLOSE_RETRY_MS ? CLOSE : NONE;
            }
            if (now - lastDoor < COOLDOWN_MS) {
                leaveStreak = 0;
                return NONE;
            }
            boolean leaving = dist > Math.max(c.closeD, f.acc) && speed > MIN_SPEED && recede > 0;
            leaveStreak = leaving ? leaveStreak + 1 : 0;
            if (leaveStreak >= (measured ? 2 : 3)) {
                leaveStreak = 0;
                closingSince = now;
                traveled = 0;
                gaveUp = NONE;
                lastError = null;
                return CLOSE;
            }
            return NONE;
        }

        // AWAY
        if (traveled >= ARM_TRAVEL_M && dist < c.openD) {
            if (openingSince < 0) {
                openingSince = now;
                lastError = null;
                return OPEN;
            }
            if (now - openingSince > OPEN_GIVE_UP_MS) {
                // never got through: count it as arrived, so the next departure closes again
                openingSince = -1;
                gaveUp = OPEN;
                state = HOME;
                lastDoor = now;
                return NONE;
            }
            return now - lastTry >= OPEN_RETRY_MS ? OPEN : NONE;
        }
        if (openingSince >= 0 && dist >= c.openD) openingSince = -1;   // drove on: try again next time in
        return NONE;
    }

    /** The answer to a request step() asked for. */
    void result(int action, boolean ok, String why, long now) {
        lastTry = now;
        if (!ok) {
            lastError = why;
            return;
        }
        lastError = null;
        lastDoor = now;
        lastEvent = action;
        lastEventWall = System.currentTimeMillis();
        gaveUp = NONE;
        if (action == CLOSE) {
            state = AWAY;                        // traveled counts from the departure, not from now
            closingSince = -1;
        } else {
            state = HOME;
            openingSince = -1;
            leaveStreak = 0;
        }
    }

    /** How long to wait for the next fix: every second near home, less often far away. */
    long pollMs(Config c) {
        if (state != AWAY || dist < 0 || openingSince >= 0) return 1000;
        double toGo = dist - c.openD;
        if (toGo <= APPROACH_M) return 1000;
        long ms = (long) (toGo / 40.0 * 1000);          // 40 m/s = 144 km/h
        return Math.max(1000, Math.min(15000, ms));
    }

    /** One sentence for the Status line on the package's page. */
    String status(Config c) {
        if (state == WAIT) return "Waiting for a GPS fix.";
        if (state == HOME) {
            if (closingSince >= 0) {
                return lastError == null ? "Closing the door."
                        : "Could not close the door yet (" + lastError + "). Trying again.";
            }
            if (gaveUp == OPEN) return "Home, but the door could not be opened" + why() + ". Closes it when you drive away.";
            if (gaveUp == CLOSE) return "Home. The door could not be closed on the last trip" + why() + ". Closes it when you drive away.";
            if (lastEvent == OPEN) return "Opened the door at " + clock(lastEventWall) + ". Closes it when you drive away.";
            return "Home. Closes the door when you drive away.";
        }
        if (openingSince >= 0 && lastError != null) {
            return "Could not open the door yet (" + lastError + "). Trying again.";
        }
        if (gaveUp == CLOSE) return "Could not close the door when you left" + why() + ". Opens it when you come back.";
        if (lastEvent == CLOSE) return "Closed the door at " + clock(lastEventWall) + ". Opens it when you come back.";
        return "Away. Opens the door when you come back.";
    }

    private String why() {
        return lastError == null ? "" : " (" + lastError + ")";
    }

    static TimeZone zone;

    static String clock(long wall) {
        SimpleDateFormat f = new SimpleDateFormat("H:mm");
        if (zone != null) f.setTimeZone(zone);
        return f.format(new Date(wall));
    }
}
