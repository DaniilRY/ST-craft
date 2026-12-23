package com.murong.stcraft.tavern;

import java.util.ArrayList;
import java.util.List;

/** Вырезает служебные метки из текста, в том числе когда они приходят кусками потока. */
public final class MarkerFilter {
    private static final List<String> MARKERS = List.of("[FOLLOW]", "[STAY]", "[FREE]", "[HOME]", "[GOHOME]", "[LIKE]", "[DISLIKE]");

    private final StringBuilder pending = new StringBuilder();
    private final List<String> found = new ArrayList<>();

    /** Возвращает текст, который уже безопасно показывать. */
    public String accept(String chunk) {
        pending.append(chunk);
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < pending.length()) {
            char c = pending.charAt(i);
            if (c != '[') {
                out.append(c);
                i++;
                continue;
            }
            String rest = pending.substring(i);
            String full = fullMarker(rest);
            if (full != null) {
                found.add(full);
                i += full.length();
            } else if (couldBePrefix(rest)) {
                break; // возможно, метка ещё не дописана
            } else {
                out.append(c);
                i++;
            }
        }
        pending.delete(0, i);
        return out.toString();
    }

    /** Конец потока: недописанный хвост это обычный текст. */
    public String finish() {
        String s = pending.toString();
        pending.setLength(0);
        return s;
    }

    public String marker() { return found.isEmpty() ? null : found.get(found.size() - 1); }
    public List<String> markers() { return found; }

    private static final String GIVE = "[GIVE:";
    private static final String AFFINITY = "[AFFINITY:";

    private static String fullMarker(String rest) {
        for (String m : MARKERS) {
            if (rest.length() >= m.length() && rest.regionMatches(true, 0, m, 0, m.length())) return m;
        }
        String give = prefixMarker(rest, GIVE, 80);
        if (give != null) return give;
        return prefixMarker(rest, AFFINITY, 24);
    }

    private static boolean couldBePrefix(String rest) {
        for (String m : MARKERS) {
            if (rest.length() < m.length() && m.regionMatches(true, 0, rest, 0, rest.length())) return true;
        }
        return isPrefixOfParamMarker(rest, GIVE, 80) || isPrefixOfParamMarker(rest, AFFINITY, 24);
    }

    private static String prefixMarker(String rest, String prefix, int maxLen) {
        if (rest.regionMatches(true, 0, prefix, 0, prefix.length())) {
            int end = rest.indexOf(']');
            if (end > 0 && end <= maxLen) return rest.substring(0, end + 1);
        }
        return null;
    }

    private static boolean isPrefixOfParamMarker(String rest, String prefix, int maxLen) {
        if (rest.length() < prefix.length()) return prefix.regionMatches(true, 0, rest, 0, rest.length());
        return rest.regionMatches(true, 0, prefix, 0, prefix.length()) && rest.indexOf(']') < 0 && rest.length() <= maxLen;
    }

    /** Последняя найденная метка ("[FOLLOW]" или "[STAY]") или null.
    private static String fullMarker(String rest) {
        for (String m : MARKERS) {
            if (rest.length() >= m.length() && rest.regionMatches(true, 0, m, 0, m.length())) return m;
        }
        return null;
    }

    private static boolean couldBePrefix(String rest) {
        for (String m : MARKERS) {
            if (rest.length() < m.length() && m.regionMatches(true, 0, rest, 0, rest.length())) return true;
        }
        return false;
    }*/
}