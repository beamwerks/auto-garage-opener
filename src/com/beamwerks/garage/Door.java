package com.beamwerks.garage;

import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.URL;
import java.net.URLEncoder;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * The open and close requests, made the way the Garmin field's background service makes them:
 * a GET, or a form POST when the body is set; Content-Type application/x-www-form-urlencoded;
 * basic authentication when a username is set. 2xx counts as done. Sent by Http.
 *
 * Beyond the watch: a body that starts with { or [ is sent as JSON, and up to two Extra Headers
 * ("Name: value") go with both requests, for APIs that want a token in a header.
 */
final class Door {

    static final class Result {
        final boolean ok;
        final int code;          // -1 when no HTTP answer
        final String why;        // for the owner: "HTTP 401" or the network error

        Result(boolean ok, int code, String why) {
            this.ok = ok;
            this.code = code;
            this.why = why;
        }
    }

    static String name(int action) {
        return action == Geofence.OPEN ? "open" : "close";
    }

    static Result fire(int action, Config c) {
        String url = c.url(action);
        if (url.length() == 0) return new Result(false, -1, "no " + name(action) + " URL is set");
        Request q;
        try {
            q = request(action, c);
        } catch (IllegalArgumentException e) {
            return new Result(false, -1, e.getMessage());
        }
        try {
            int code = Http.send(q.method, url, q.body, q.type, q.auth, q.headers, trust());
            boolean ok = code >= 200 && code < 300;
            return new Result(ok, code, "HTTP " + code);
        } catch (Exception e) {
            return new Result(false, -1, explain(e));
        }
    }

    // ---- what a request sends ---------------------------------------------------------------------

    static final String FORM = "application/x-www-form-urlencoded";
    static final String JSON = "application/json";

    static final class Request {
        final String method;
        final byte[] body;           // null for none
        final String type;           // Content-Type
        final String auth;           // Authorization from the username, or null
        final List<String[]> headers;

        Request(String method, byte[] body, String type, String auth, List<String[]> headers) {
            this.method = method;
            this.body = body;
            this.type = type;
            this.auth = auth;
            this.headers = headers;
        }
    }

    /**
     * The body decides the request:
     *   empty, or one character      GET, as on the watch
     *   starts with { or [           POST of the body as written, application/json; it must be JSON
     *   an Extra Header Content-Type POST of the body as written, with that type
     *   otherwise                    POST of the a=1&b=2 fields, form-encoded, as on the watch
     * An Extra Header with the name of one the request sets itself (Authorization, Content-Type,
     * User-Agent, Accept) takes its place. Throws with the owner's words when a setting will not do.
     */
    static Request request(int action, Config c) {
        String which = action == Geofence.OPEN ? "Open" : "Close";
        List<String[]> headers = headers(c);
        String auth = null;
        try {
            if (c.user.length() > 0) auth = "Basic " + base64((c.user + ":" + c.pass).getBytes("UTF-8"));
            String body = c.body(action);
            String typed = Http.find(headers, "Content-Type");
            if (body.startsWith("{") || body.startsWith("[")) {
                String bad = Json.error(body);
                if (bad != null) throw new IllegalArgumentException("the " + which + " Body is not valid JSON: " + bad);
                return new Request("POST", body.getBytes("UTF-8"), typed != null ? typed : JSON, auth, headers);
            }
            if (typed != null) {
                if (body.length() == 0) return new Request("GET", null, typed, auth, headers);
                return new Request("POST", body.getBytes("UTF-8"), typed, auth, headers);
            }
            if (body.length() > 1) {                     // Garmin: body.length() > 1 means POST
                return new Request("POST", formBody(body).getBytes("UTF-8"), FORM, auth, headers);
            }
            return new Request("GET", null, FORM, auth, headers);
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Both requests' problems, for the Test button: null when the settings will do. */
    static String problem(Config c) {
        try {
            if (c.openUrl.length() > 0) request(Geofence.OPEN, c);
            if (c.closeUrl.length() > 0) request(Geofence.CLOSE, c);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    /** Headers no setting may send: the request's own framing. */
    static final String[] FRAMING = {
        "host", "content-length", "transfer-encoding", "connection", "keep-alive", "proxy-connection",
        "te", "trailer", "upgrade", "expect",
    };

    static List<String[]> headers(Config c) {
        List<String[]> out = new ArrayList<String[]>();
        String[] raw = {c.header1, c.header2};
        String[] label = {"Extra Header", "Second Extra Header"};
        for (int i = 0; i < raw.length; i++) {
            if (raw[i].length() == 0) continue;
            String[] h = header(raw[i], label[i]);
            if (Http.find(out, h[0]) != null) {
                throw new IllegalArgumentException("the two Extra Headers both set " + h[0]);
            }
            out.add(h);
        }
        return out;
    }

    /** "Name: value" as RFC 9110 has it: a token, a colon, then visible ASCII, spaces and tabs. */
    static String[] header(String raw, String label) {
        int colon = raw.indexOf(':');
        if (colon <= 0) throw new IllegalArgumentException("the " + label + " must look like Name: value");
        String name = raw.substring(0, colon);
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            boolean token = ch >= 'a' && ch <= 'z' || ch >= 'A' && ch <= 'Z' || ch >= '0' && ch <= '9'
                    || "!#$%&'*+-.^_`|~".indexOf(ch) >= 0;
            if (!token) {
                throw new IllegalArgumentException("the " + label + "'s name may only have letters, digits and dashes, "
                        + "and no space before the colon");
            }
        }
        for (int i = 0; i < FRAMING.length; i++) {
            if (name.equalsIgnoreCase(FRAMING[i])) {
                throw new IllegalArgumentException("the " + label + " cannot set " + name
                        + ": the request sets it itself");
            }
        }
        String value = raw.substring(colon + 1).trim();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if ((ch < 0x20 && ch != '\t') || ch >= 0x7f) {
                throw new IllegalArgumentException("the " + label + "'s value must be plain ASCII, without curly quotes");
            }
        }
        return new String[] {name, value};
    }

    /**
     * Garmin's performClick: the body "a=1&b=2" becomes a parameter dictionary (pairs that do not
     * split into exactly a key and a value are dropped), which Connect IQ sends form-encoded.
     */
    static String formBody(String body) {
        StringBuilder sb = new StringBuilder();
        String[] pairs = body.split("&");
        for (int i = 0; i < pairs.length; i++) {
            String[] kv = pairs[i].split("=", -1);
            if (kv.length != 2 || kv[0].length() == 0) continue;
            if (sb.length() > 0) sb.append('&');
            try {
                sb.append(URLEncoder.encode(kv[0], "UTF-8")).append('=').append(URLEncoder.encode(kv[1], "UTF-8"));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        return sb.toString();
    }

    /** Proves DNS, the route and TLS to the URL's server with a HEAD to its root. No auth, no door. */
    static String probe(String url) {
        if (url.length() == 0) return "not set";
        try {
            URL u = Http.parse(url);
            return "ok (HTTP " + Http.send("HEAD", u.getProtocol() + "://" + u.getAuthority() + "/", null, null, null,
                    trust()) + ")";
        } catch (Exception e) {
            return "FAIL " + explain(e);
        }
    }

    /** The owner's words for a failed request. */
    static String explain(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof CertificateException || t instanceof java.security.cert.CertPathValidatorException) {
                return "the server's certificate is not accepted: " + Main.oneLine(t);
            }
        }
        return Main.oneLine(e);
    }

    // ---- trust ------------------------------------------------------------------------------------

    private static X509TrustManager trust;

    static synchronized X509TrustManager trust() throws Exception {
        if (trust == null) trust = new RootsTrust();
        return trust;
    }

    /**
     * The system's roots first; then the current public roots shipped in roots.pem, for a unit whose
     * 2014-era store lacks them (Let's Encrypt's ISRG Root X1, for one).
     */
    static final class RootsTrust implements X509TrustManager {
        final X509TrustManager system;
        final X509TrustManager bundled;

        RootsTrust() throws Exception {
            system = trustFor(null);
            X509TrustManager b = null;
            try {
                String pemAll = Main.readAll(new FileInputStream(Main.env("GARAGE_ROOTS", Main.home() + "/roots.pem")));
                KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
                ks.load(null, null);
                CertificateFactory cf = CertificateFactory.getInstance("X.509");
                String[] parts = pemAll.split("-----END CERTIFICATE-----");
                int n = 0;
                for (int i = 0; i < parts.length; i++) {
                    int at = parts[i].indexOf("-----BEGIN CERTIFICATE-----");
                    if (at < 0) continue;
                    String pem = parts[i].substring(at) + "-----END CERTIFICATE-----\n";
                    try {
                        ks.setCertificateEntry("root" + n++,
                                cf.generateCertificate(new ByteArrayInputStream(pem.getBytes("US-ASCII"))));
                    } catch (Exception skip) {
                        // a root this platform cannot parse
                    }
                }
                b = trustFor(ks);
            } catch (Exception e) {
                b = null;
            }
            bundled = b;
        }

        static X509TrustManager trustFor(KeyStore ks) throws Exception {
            TrustManagerFactory f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            f.init(ks);
            TrustManager[] all = f.getTrustManagers();
            for (int i = 0; i < all.length; i++) {
                if (all[i] instanceof X509TrustManager) return (X509TrustManager) all[i];
            }
            throw new IllegalStateException("no X509TrustManager");
        }

        public void checkClientTrusted(X509Certificate[] chain, String auth) throws CertificateException {
            system.checkClientTrusted(chain, auth);
        }

        public void checkServerTrusted(X509Certificate[] chain, String auth) throws CertificateException {
            try {
                system.checkServerTrusted(chain, auth);
            } catch (CertificateException e) {
                if (bundled == null) throw e;
                try {
                    bundled.checkServerTrusted(chain, auth);
                } catch (CertificateException alsoBundled) {
                    throw e;                 // the system's reason: expired, weak, an unknown root
                }
            }
        }

        public X509Certificate[] getAcceptedIssuers() {
            return system.getAcceptedIssuers();
        }
    }

    static final char[] B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    static String base64(byte[] in) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < in.length; i += 3) {
            int b0 = in[i] & 255;
            int b1 = i + 1 < in.length ? in[i + 1] & 255 : 0;
            int b2 = i + 2 < in.length ? in[i + 2] & 255 : 0;
            sb.append(B64[b0 >> 2]);
            sb.append(B64[((b0 & 3) << 4) | (b1 >> 4)]);
            sb.append(i + 1 < in.length ? B64[((b1 & 15) << 2) | (b2 >> 6)] : '=');
            sb.append(i + 2 < in.length ? B64[b2 & 63] : '=');
        }
        return sb.toString();
    }
}
