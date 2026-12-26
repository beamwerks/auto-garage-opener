package com.beamwerks.garage;

/**
 * The "Status" line on the package's page in NEMESIS Manager (an info setting). Each change is
 * written to storage, so it is set only when the sentence changes, and a sentence that is not a
 * door event has to hold for a few seconds first, so a GPS that comes and goes does not churn it.
 */
class Status {

    static final long SETTLE_MS = 5000;
    static final long RETRY_MS = 60000;    // a write that failed is tried again after this

    private String written;
    private String pending;
    private long pendingSince;
    private String failed;
    private long failedAt;

    void set(String text, boolean now, long mono) {
        if (text.equals(written)) {
            pending = null;
            return;
        }
        if (!text.equals(pending)) {
            pending = text;
            pendingSince = mono;
        }
        if (now || mono - pendingSince >= SETTLE_MS) {
            if (text.equals(failed) && mono - failedAt < RETRY_MS) return;
            if (write(text)) {
                written = text;
                failed = null;
            } else {
                failed = text;
                failedAt = mono;
            }
            pending = null;
        }
    }

    /** nemesis setting set --quiet: saved without running changed= or restarting our own services. */
    boolean write(String text) {
        String t = text.replace('\n', ' ').replace('\r', ' ');
        if (t.length() > 250) t = t.substring(0, 250);
        try {
            String out = Main.run(10000, Main.env("GARAGE_NEMESIS", "nemesis"), "setting", "set", "--quiet",
                    Settings.ID, "status", t);
            if (Main.lastExit != 0) {
                Main.log("status not saved: " + Main.lastLine(out));
                return false;
            }
            return true;
        } catch (Exception e) {
            Main.log("status not saved: " + Main.oneLine(e));
            return false;
        }
    }
}
