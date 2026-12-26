package com.beamwerks.garage;

/**
 * The GarageField settings, with the same names and meaning as the Garmin data field's properties
 * (latitude, longitude, opendistance, closedistance, openurl, closeurl, openbody, closebody,
 * username, password), plus "enabled" for the car and "header", "header2" for APIs that want one.
 */
final class Config {
    final boolean enabled;
    final double lat, lon;            // NaN when not set
    final double openD, closeD;       // metres
    final String openUrl, closeUrl, openBody, closeBody, user, pass;
    final String header1, header2;    // "Name: value", or empty

    Config(Settings s) {
        enabled = s.on("enabled", true);
        lat = s.d("latitude", Double.NaN);
        lon = s.d("longitude", Double.NaN);
        openD = Math.max(1, s.d("opendistance", 75));
        closeD = Math.max(0, s.d("closedistance", 10));
        openUrl = s.s("openurl");
        closeUrl = s.s("closeurl");
        openBody = s.s("openbody");
        closeBody = s.s("closebody");
        user = s.raw("username");
        pass = s.raw("password");
        header1 = s.s("header");
        header2 = s.s("header2");
    }

    /** The Garmin field shipped 1,1 as its "not set yet" home; treat that like empty. */
    boolean homeSet() {
        if (Double.isNaN(lat) || Double.isNaN(lon)) return false;
        if (Math.abs(lat) > 90 || Math.abs(lon) > 180) return false;
        return !(lat == 1 && lon == 1) && !(lat == 0 && lon == 0);
    }

    boolean urlsSet() {
        return openUrl.length() > 0 && closeUrl.length() > 0;
    }

    String url(int action) {
        return action == Geofence.OPEN ? openUrl : closeUrl;
    }

    String body(int action) {
        return action == Geofence.OPEN ? openBody : closeBody;
    }

    /** What makes the geofence start over when it changes. */
    String homeKey() {
        return lat + "," + lon;
    }
}
