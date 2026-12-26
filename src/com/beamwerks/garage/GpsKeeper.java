package com.beamwerks.garage;

import android.content.Context;
import android.content.ContextWrapper;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * Keeps the head unit's GPS running, so "dumpsys location" always has a fix from the last second
 * or two, also when no navigation is on. Runs as uid system (service garage.field/gps): the
 * location service only takes a request from a uid that owns the package it names, and root owns
 * none, while uid 1000 owns "android".
 *
 * There is no Context under app_process, so this builds the LocationManager the framework would,
 * from the "location" binder, with a Context that only answers getPackageName().
 */
final class GpsKeeper {

    static int fixes;

    static void run() throws Exception {
        Main.log("gps keeper " + Main.VERSION + " start, uid " + Main.uid());
        Looper.prepareMainLooper();
        IBinder binder = null;
        long wait = 5000;
        while (true) {
            try {
                binder = service("location");
                if (binder == null) throw new IllegalStateException("the location service is not up yet");
                LocationManager lm = manager(binder);
                if (!lm.getAllProviders().contains(LocationManager.GPS_PROVIDER)) {
                    throw new IllegalStateException("no gps provider; there are " + lm.getAllProviders());
                }
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, LISTENER, Looper.getMainLooper());
                Main.log("gps requested every 1 s as package " + packageName());
                break;
            } catch (Throwable t) {
                Main.log("gps request failed: " + Main.oneLine(t) + "; again in " + wait / 1000 + " s");
                Thread.sleep(wait);
                wait = Math.min(wait * 2, 300000);
            }
        }
        watch(binder);
        Looper.loop();
    }

    /** system_server restarted: our request went with it. Exit, so NEMESIS starts this again. */
    static void watch(final IBinder binder) {
        Thread t = new Thread() {
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(30000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (!binder.pingBinder()) {
                        Main.log("the location service went away; restarting");
                        System.exit(3);
                    }
                }
            }
        };
        t.setDaemon(true);
        t.start();
    }

    static final LocationListener LISTENER = new LocationListener() {
        public void onLocationChanged(Location l) {
            fixes++;
            if (fixes == 1) Main.log("first fix: " + Gps.fmt6(l.getLatitude()) + "," + Gps.fmt6(l.getLongitude())
                    + (l.hasAccuracy() ? " acc=" + Math.round(l.getAccuracy()) + "m" : ""));
        }

        // all four: on API 19 they are abstract
        public void onStatusChanged(String provider, int status, Bundle extras) { }
        public void onProviderEnabled(String provider) { Main.log("gps turned on"); }
        public void onProviderDisabled(String provider) { Main.log("gps turned off in the unit's settings"); }
    };

    static IBinder service(String name) throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        return (IBinder) sm.getMethod("getService", String.class).invoke(null, name);
    }

    static LocationManager manager(IBinder binder) throws Exception {
        Class<?> ilm = Class.forName("android.location.ILocationManager");
        Class<?> stub = Class.forName("android.location.ILocationManager$Stub");
        Method asInterface = stub.getMethod("asInterface", IBinder.class);
        Object service = asInterface.invoke(null, binder);
        Constructor<LocationManager> ctor = LocationManager.class.getDeclaredConstructor(Context.class, ilm);
        ctor.setAccessible(true);
        final String pkg = packageName();
        Context ctx = new ContextWrapper(null) {
            @Override
            public String getPackageName() {
                return pkg;
            }

            @Override
            public String getOpPackageName() {
                return pkg;
            }
        };
        return ctor.newInstance(ctx, service);
    }

    /** A package the calling uid owns. */
    static String packageName() {
        int uid = Main.uid();
        if (uid == 2000) return "com.android.shell";   // adb shell, for trying it on an emulator
        return "android";                               // uid 1000
    }
}
