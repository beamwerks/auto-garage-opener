package com.beamwerks.garage;

/**
 * Checks that a body is JSON (RFC 8259) before it is sent, so a typo on the head unit's keyboard,
 * a curly quote above all, shows on the Test button instead of as an HTTP 400 from the server.
 * It only checks; the body goes out exactly as written.
 */
final class Json {

    static final int MAX_DEPTH = 32;

    private final String s;
    private int i;

    private Json(String s) {
        this.s = s;
    }

    /** null when s is one JSON value, else where and why it is not. */
    static String error(String s) {
        Json j = new Json(s);
        try {
            j.ws();
            j.value(0);
            j.ws();
            if (j.i < s.length()) throw j.bad();
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    private void value(int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("it is nested too deep");
        if (i >= s.length()) throw bad();
        char c = s.charAt(i);
        if (c == '{') {
            i++;
            ws();
            if (at('}')) return;
            while (true) {
                ws();
                string();
                ws();
                expect(':');
                ws();
                value(depth + 1);
                ws();
                if (at(',')) continue;
                expect('}');
                return;
            }
        }
        if (c == '[') {
            i++;
            ws();
            if (at(']')) return;
            while (true) {
                ws();
                value(depth + 1);
                ws();
                if (at(',')) continue;
                expect(']');
                return;
            }
        }
        if (c == '"') {
            string();
            return;
        }
        if (c == '-' || (c >= '0' && c <= '9')) {
            number();
            return;
        }
        if (word("true") || word("false") || word("null")) return;
        throw bad();
    }

    private void string() {
        if (i >= s.length() || s.charAt(i) != '"') throw bad();
        i++;
        while (true) {
            if (i >= s.length()) throw new IllegalArgumentException("a text in quotes has no closing quote");
            char c = s.charAt(i);
            if (c == '"') {
                i++;
                return;
            }
            if (c < 0x20) throw bad();
            i++;
            if (c == '\\') {
                if (i >= s.length()) throw bad();
                char e = s.charAt(i++);
                if (e == 'u') {
                    for (int k = 0; k < 4; k++) {
                        if (i >= s.length() || Character.digit(s.charAt(i), 16) < 0) throw bad();
                        i++;
                    }
                } else if ("\"\\/bfnrt".indexOf(e) < 0) {
                    i--;
                    throw bad();
                }
            }
        }
    }

    private void number() {
        at('-');
        if (at('0')) {
            // no leading zeros
        } else {
            digits();
        }
        if (at('.')) digits();
        if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
            i++;
            if (!at('+')) at('-');
            digits();
        }
    }

    private void digits() {
        int start = i;
        while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
        if (i == start) throw bad();
    }

    private boolean word(String w) {
        if (!s.startsWith(w, i)) return false;
        i += w.length();
        return true;
    }

    private boolean at(char c) {
        if (i < s.length() && s.charAt(i) == c) {
            i++;
            return true;
        }
        return false;
    }

    private void expect(char c) {
        if (!at(c)) throw bad();
    }

    private void ws() {
        while (i < s.length() && " \t\r\n".indexOf(s.charAt(i)) >= 0) i++;
    }

    private IllegalArgumentException bad() {
        if (i >= s.length()) return new IllegalArgumentException("it ends too early");
        char c = s.charAt(i);
        String what = c == '\u201c' || c == '\u201d' || c == '\u2018' || c == '\u2019' || c == '\u00ab' || c == '\u00bb'
                ? "a curly quote (JSON needs straight ones)"
                : c < 0x20 ? "a control character" : "the character " + c;
        return new IllegalArgumentException("at character " + (i + 1) + ", " + what);
    }
}
