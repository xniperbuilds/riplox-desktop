package com.xniperbuilds.sendtoriplox;

import java.net.URI;
import java.net.URLDecoder;

/** Reading a pairing code out of whatever a scanned QR code held. No Android in here. */
final class PairCode {

    private PairCode() {
    }

    /**
     * room.key.code out of anything Riplox prints as a pairing QR code.
     *
     * Three shapes: the pairing link the PC puts in the QR code
     * (https://relay/p/ROOM#k=KEY&c=CODE&l=...), the riploxsend://pair link
     * the pairing page hands over, and the bare code itself. Anything else is
     * not a pairing code and returns null.
     */
    static String from(String text) {
        if (text == null) {
            return null;
        }
        String t = text.trim();
        if (t.matches(CODE)) {
            return t;
        }
        // java.net.URI rather than android.net.Uri, so this can be tested off
        // the phone - tests/PairCodeTest.java runs it on a plain JVM.
        try {
            URI uri = new URI(t);
            if ("riploxsend".equals(uri.getScheme())) {
                String c = param(uri.getRawQuery(), "c");
                if (c == null) {
                    return null;
                }
                c = URLDecoder.decode(c, "UTF-8").trim();
                return from(c) != null && !c.contains("://") ? c : null;
            }
            String path = uri.getRawPath();
            String fragment = uri.getRawFragment();
            if (path == null || fragment == null || !path.startsWith("/p/")) {
                return null;
            }
            String room = path.substring(3);
            if (room.endsWith("/")) {
                room = room.substring(0, room.length() - 1);
            }
            String key = param(fragment, "k");
            String code = param(fragment, "c");
            if (key == null || code == null) {
                return null;
            }
            String joined = room + "." + key + "." + code;
            return joined.matches(CODE) ? joined : null;
        } catch (Exception exc) {
            return null;
        }
    }

    private static final String CODE =
            "[a-f0-9]{16,64}\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+";

    private static String param(String query, String name) {
        if (query == null) {
            return null;
        }
        for (String pair : query.split("&")) {
            if (pair.startsWith(name + "=")) {
                return pair.substring(name.length() + 1);
            }
        }
        return null;
    }
}
