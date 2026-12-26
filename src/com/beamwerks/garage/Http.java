package com.beamwerks.garage;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.Socket;
import java.net.URL;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Vector;

import javax.net.ssl.X509TrustManager;

import org.bouncycastle.tls.AlertDescription;
import org.bouncycastle.tls.CipherSuite;
import org.bouncycastle.tls.DefaultTlsClient;
import org.bouncycastle.tls.NameType;
import org.bouncycastle.tls.ServerName;
import org.bouncycastle.tls.ServerOnlyTlsAuthentication;
import org.bouncycastle.tls.TlsAuthentication;
import org.bouncycastle.tls.TlsClientProtocol;
import org.bouncycastle.tls.TlsFatalAlert;
import org.bouncycastle.tls.TlsServerCertificate;
import org.bouncycastle.tls.TlsUtils;
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto;

/**
 * Just enough HTTP/1.1 for the door: one request, its status code, redirects followed.
 *
 * HTTPS goes through BouncyCastle's TLS 1.2/1.3, not the platform's: Android 4.4 has no AES-GCM or
 * ChaCha20, and most servers now accept nothing else (IFTTT, Zapier, Home Assistant Cloud, GitHub,
 * Netlify, Vercel...). The server's certificate is still checked by the platform's trust manager
 * (plus roots.pem, see Door.RootsTrust) and its name against the URL's host.
 */
final class Http {

    static final int CONNECT_MS = 10000;
    static final int READ_MS = 15000;
    static final int MAX_REDIRECTS = 5;
    static final String USER_AGENT = "AutoGarageOpener-NEMESIS/1";

    static final class Response {
        int code;
        String location;
    }

    /** Sends the request and returns the final status code; body null for none. */
    static int send(String method, String url, byte[] body, String type, String auth, X509TrustManager trust)
            throws IOException {
        return send(method, url, body, type, auth, null, trust);
    }

    /**
     * headers: the owner's {name, value} pairs, or null. One with the name of a header the request
     * sets itself replaces it. They and auth go to the URL's own server only: a redirect elsewhere
     * drops them, as browsers drop the password.
     */
    static int send(String method, String url, byte[] body, String type, String auth, List<String[]> headers,
            X509TrustManager trust) throws IOException {
        URL u = parse(url);
        for (int hop = 0; ; hop++) {
            Response r = once(method, u, body, type, auth, headers, trust);
            if (!redirect(r.code) || r.location == null || r.location.length() == 0 || hop >= MAX_REDIRECTS) {
                return r.code;
            }
            URL next = parse(new URL(u, r.location).toString());
            if (r.code == 303 || ((r.code == 301 || r.code == 302) && method.equals("POST"))) {
                method = "GET";              // what browsers and OkHttp do
                body = null;
            }
            if (!sameOrigin(u, next) && !upgrade(u, next)) {   // the password and tokens stay with their server
                auth = null;
                headers = null;
            }
            u = next;
        }
    }

    /** The value of the header with this name, any case, or null. */
    static String find(List<String[]> headers, String name) {
        if (headers == null) return null;
        for (int i = 0; i < headers.size(); i++) {
            if (headers.get(i)[0].equalsIgnoreCase(name)) return headers.get(i)[1];
        }
        return null;
    }

    static boolean redirect(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    static URL parse(String url) throws IOException {
        URL u;
        try {
            u = new URL(url);
        } catch (MalformedURLException e) {
            throw new IOException("not a URL: " + url);
        }
        String p = u.getProtocol().toLowerCase(Locale.US);
        if (!p.equals("http") && !p.equals("https")) throw new IOException("only http and https URLs work, not " + p);
        String h = host(u);
        if (h.length() == 0) throw new IOException("the URL has no server name");
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            if (c <= ' ' || c >= 0x7f) throw new IOException("the server name must be plain ASCII");
        }
        return u;
    }

    static boolean https(URL u) {
        return u.getProtocol().equalsIgnoreCase("https");
    }

    static String host(URL u) {
        String h = u.getHost();
        if (h.startsWith("[") && h.endsWith("]")) h = h.substring(1, h.length() - 1);
        return h;
    }

    static int port(URL u) {
        return u.getPort() >= 0 ? u.getPort() : https(u) ? 443 : 80;
    }

    /** http://host/ to https://host/: the same server, now encrypted; what was sent in clear may follow. */
    static boolean upgrade(URL a, URL b) {
        return !https(a) && port(a) == 80 && https(b) && port(b) == 443 && host(a).equalsIgnoreCase(host(b));
    }

    static boolean sameOrigin(URL a, URL b) {
        return a.getProtocol().equalsIgnoreCase(b.getProtocol()) && host(a).equalsIgnoreCase(host(b))
                && port(a) == port(b);
    }

    static Response once(String method, URL u, byte[] body, String type, String auth, List<String[]> headers,
            X509TrustManager trust) throws IOException {
        String host = host(u);
        int port = port(u);
        Socket s = connect(host, port);
        try {
            s.setSoTimeout(READ_MS);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            if (https(u)) {
                TlsClientProtocol tls = new TlsClientProtocol(in, out);
                tls.connect(new Client(host, trust));
                in = tls.getInputStream();
                out = tls.getOutputStream();
            }
            out.write(request(method, u, body, type, auth, headers));
            out.flush();
            return read(new BufferedInputStream(in));
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * The first address, then the first of the other family: on a network that hands out IPv6 but
     * cannot route it, the request costs one connect timeout instead of failing.
     */
    static Socket connect(String host, int port) throws IOException {
        InetAddress[] all = InetAddress.getAllByName(host);
        List<InetAddress> tries = new ArrayList<InetAddress>();
        tries.add(all[0]);
        for (int i = 1; i < all.length; i++) {
            if ((all[i] instanceof Inet6Address) != (all[0] instanceof Inet6Address)) {
                tries.add(all[i]);
                break;
            }
        }
        IOException last = null;
        for (int i = 0; i < tries.size(); i++) {
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(tries.get(i), port), CONNECT_MS);
                return s;
            } catch (IOException e) {
                last = e;
                try {
                    s.close();
                } catch (IOException ignored) {
                }
            }
        }
        throw last;
    }

    static byte[] request(String method, URL u, byte[] body, String type, String auth, List<String[]> headers)
            throws IOException {
        StringBuilder h = new StringBuilder();
        h.append(method).append(' ').append(target(u)).append(" HTTP/1.1\r\n");
        String host = host(u);
        h.append("Host: ").append(host.indexOf(':') >= 0 ? "[" + host + "]" : host);
        if (u.getPort() >= 0 && u.getPort() != u.getDefaultPort()) h.append(':').append(u.getPort());
        h.append("\r\n");
        if (find(headers, "User-Agent") == null) h.append("User-Agent: ").append(USER_AGENT).append("\r\n");
        if (find(headers, "Accept") == null) h.append("Accept: */*\r\n");
        h.append("Connection: close\r\n");
        if (type != null && find(headers, "Content-Type") == null) h.append("Content-Type: ").append(type).append("\r\n");
        if (auth != null && find(headers, "Authorization") == null) h.append("Authorization: ").append(auth).append("\r\n");
        if (headers != null) {
            for (int i = 0; i < headers.size(); i++) {
                String[] x = headers.get(i);
                for (int k = 0; k < 2; k++) {
                    if (x[k].indexOf('\r') >= 0 || x[k].indexOf('\n') >= 0) throw new IOException("a header with a line break");
                }
                h.append(x[0]).append(": ").append(x[1]).append("\r\n");
            }
        }
        if (body != null || method.equals("POST")) {
            h.append("Content-Length: ").append(body == null ? 0 : body.length).append("\r\n");
        }
        h.append("\r\n");
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(h.toString().getBytes("UTF-8"));
        if (body != null) b.write(body);
        return b.toByteArray();
    }

    /** The path and query as sent: spaces, controls and non-ASCII percent-encoded, the rest as typed. */
    static String target(URL u) throws IOException {
        String f = u.getFile();
        if (f.length() == 0) f = "/";
        if (!f.startsWith("/")) f = "/" + f;
        StringBuilder sb = new StringBuilder();
        byte[] b = f.getBytes("UTF-8");
        for (int i = 0; i < b.length; i++) {
            int c = b[i] & 255;
            if (c <= 0x20 || c >= 0x7f) {
                sb.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16)))
                        .append(Character.toUpperCase(Character.forDigit(c & 15, 16)));
            } else {
                sb.append((char) c);
            }
        }
        return sb.toString();
    }

    /** The status line and headers; the body is not needed. Skips 100 Continue and the like. */
    static Response read(InputStream in) throws IOException {
        while (true) {
            String status = line(in);
            if (!status.startsWith("HTTP/")) throw new IOException("not an HTTP answer: " + clip(status));
            int sp = status.indexOf(' ');
            int code = -1;
            if (sp > 0 && status.length() >= sp + 4) {
                try {
                    code = Integer.parseInt(status.substring(sp + 1, sp + 4));
                } catch (NumberFormatException ignored) {
                }
            }
            if (code < 100 || code > 999) throw new IOException("not an HTTP answer: " + clip(status));
            Response r = new Response();
            r.code = code;
            for (int n = 0; ; n++) {
                String h = line(in);
                if (h.length() == 0) break;
                if (n > 200) throw new IOException("too many HTTP headers");
                if (h.regionMatches(true, 0, "Location:", 0, 9)) r.location = h.substring(9).trim();
            }
            if (code >= 100 && code < 200 && code != 101) continue;
            return r;
        }
    }

    static String line(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        while (true) {
            int c = in.read();
            if (c < 0) throw new EOFException("the server closed the connection without a complete answer");
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 8192) throw new IOException("an HTTP header line over 8 KB");
        }
        return sb.toString();
    }

    static String clip(String s) {
        return s.length() > 60 ? s.substring(0, 60) + "..." : s;
    }

    // ---- TLS --------------------------------------------------------------------------------------

    /** Forward-secret suites only: TLS 1.3, then ECDHE with AEAD, then ECDHE CBC for older servers. */
    static final int[] SUITES = {
        CipherSuite.TLS_AES_128_GCM_SHA256,
        CipherSuite.TLS_CHACHA20_POLY1305_SHA256,
        CipherSuite.TLS_AES_256_GCM_SHA384,
        CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256,
        CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,
        CipherSuite.TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256,
        CipherSuite.TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256,
        CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384,
        CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,
        CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA256,
        CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA256,
        CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_CBC_SHA,
        CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_CBC_SHA,
        CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_CBC_SHA,
        CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_CBC_SHA,
    };

    private static SecureRandom random;

    static synchronized SecureRandom random() {
        if (random == null) random = new SecureRandom();
        return random;
    }

    static final class Client extends DefaultTlsClient {
        final String host;
        final X509TrustManager trust;

        Client(String host, X509TrustManager trust) {
            super(new BcTlsCrypto(random()));
            this.host = host;
            this.trust = trust;
        }

        @Override
        protected int[] getSupportedCipherSuites() {
            return TlsUtils.getSupportedCipherSuites(getCrypto(), SUITES);
        }

        @Override
        protected Vector<ServerName> getSNIServerNames() {
            if (ipLiteral(host)) return null;           // no SNI for an address
            Vector<ServerName> v = new Vector<ServerName>(1);
            try {
                v.addElement(new ServerName(NameType.host_name, host.toLowerCase(Locale.US).getBytes("US-ASCII")));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            return v;
        }

        @Override
        public int getHandshakeTimeoutMillis() {
            return READ_MS;
        }

        @Override
        public TlsAuthentication getAuthentication() {
            return new ServerOnlyTlsAuthentication() {
                public void notifyServerCertificate(TlsServerCertificate sc) throws IOException {
                    try {
                        verify(chain(sc.getCertificate()), host, trust);
                    } catch (CertificateException e) {
                        throw new TlsFatalAlert(AlertDescription.bad_certificate, e);
                    }
                }
            };
        }
    }

    static X509Certificate[] chain(org.bouncycastle.tls.Certificate c) throws IOException, CertificateException {
        if (c == null || c.isEmpty()) throw new CertificateException("the server sent no certificate");
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        X509Certificate[] out = new X509Certificate[c.getLength()];
        for (int i = 0; i < out.length; i++) {
            out[i] = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(c.getCertificateAt(i).getEncoded()));
        }
        return out;
    }

    /** The chain must lead to a trusted root, and the first certificate must name the host. */
    static void verify(X509Certificate[] chain, String host, X509TrustManager trust) throws CertificateException {
        // only ECDHE and TLS 1.3 suites are offered: the certificate's key signs, it does not encrypt
        boolean ec = "EC".equals(chain[0].getPublicKey().getAlgorithm());
        trust.checkServerTrusted(chain, ec ? "ECDHE_ECDSA" : "ECDHE_RSA");
        if (!nameMatches(host, chain[0])) {
            throw new CertificateException("the certificate is for " + names(chain[0]) + ", not " + host);
        }
    }

    // ---- host names (RFC 6125: subjectAltName only, one leftmost wildcard label) ------------------

    static boolean nameMatches(String host, X509Certificate cert) throws CertificateException {
        String h = norm(host);
        boolean ip = ipLiteral(h);
        Collection<List<?>> sans = cert.getSubjectAlternativeNames();
        if (sans == null) return false;
        for (List<?> e : sans) {
            if (e.size() < 2 || !(e.get(0) instanceof Integer) || !(e.get(1) instanceof String)) continue;
            int t = ((Integer) e.get(0)).intValue();
            String v = (String) e.get(1);
            if (ip && t == 7 && sameAddress(h, v)) return true;
            if (!ip && t == 2 && dnsMatches(h, norm(v))) return true;
        }
        return false;
    }

    static String names(X509Certificate cert) {
        StringBuilder sb = new StringBuilder();
        try {
            Collection<List<?>> sans = cert.getSubjectAlternativeNames();
            if (sans != null) {
                for (List<?> e : sans) {
                    if (e.size() < 2 || !(e.get(1) instanceof String)) continue;
                    if (sb.length() > 60) {
                        sb.append(", ...");
                        break;
                    }
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(e.get(1));
                }
            }
        } catch (CertificateException ignored) {
        }
        return sb.length() == 0 ? "no host name" : sb.toString();
    }

    static String norm(String s) {
        s = s.toLowerCase(Locale.US);
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    static boolean dnsMatches(String host, String pattern) {
        if (host.length() == 0 || pattern.length() == 0) return false;
        if (!pattern.startsWith("*.")) return pattern.indexOf('*') < 0 && host.equals(pattern);
        String suffix = pattern.substring(1);                         // ".example.com"
        if (suffix.indexOf('*') >= 0 || suffix.indexOf('.', 1) < 0) return false;   // "*.com" is too wide
        if (!host.endsWith(suffix)) return false;
        String label = host.substring(0, host.length() - suffix.length());
        return label.length() > 0 && label.indexOf('.') < 0;
    }

    static boolean ipLiteral(String h) {
        if (h.indexOf(':') >= 0) return true;
        return h.matches("\\d{1,3}(\\.\\d{1,3}){3}");
    }

    static boolean sameAddress(String a, String b) {
        if (!ipLiteral(b)) return false;
        try {
            return InetAddress.getByName(a).equals(InetAddress.getByName(b));
        } catch (IOException e) {
            return false;
        }
    }
}
