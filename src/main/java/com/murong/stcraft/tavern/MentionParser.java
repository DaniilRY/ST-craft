package com.murong.stcraft.tavern;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Разбирает упоминания @<имя> (и @"Имя с пробелами") в любой части сообщения,
 * сохраняя порядок первого упоминания и не срабатывая на email@domain.
 */
public final class MentionParser
{
    private MentionParser() {}

    public record Candidate<T>(
            String key,
            String name,
            boolean preferred,
            double distanceSqr,
            T value
    ) {}

    public record Span(int start, int end, String display) {}

    public record Parsed<T>(
            String rawText,
            String cleanText,
            boolean hasMessageContent,
            List<Candidate<T>> mentions,
            List<String> unknownTokens,
            List<Span> highlightedSpans
    ) {
        public boolean hasMentions() {
            return !mentions.isEmpty();
        }

        /** Форматирует исходный текст для игрового чата с подсветкой распознанных @тегов. */
        public MutableComponent formatHighlighted(ChatFormatting baseColor, ChatFormatting tagColor) {
            if (highlightedSpans.isEmpty()) {
                return Component.literal(rawText).withStyle(baseColor);
            }
            MutableComponent out = Component.empty();
            int cursor = 0;
            for (Span sp : highlightedSpans) {
                if (sp.start() > cursor) {
                    out.append(Component.literal(rawText.substring(cursor, sp.start())).withStyle(baseColor));
                }
                out.append(Component.literal("@" + sp.display()).withStyle(tagColor));
                cursor = sp.end();
            }
            if (cursor < rawText.length()) {
                out.append(Component.literal(rawText.substring(cursor)).withStyle(baseColor));
            }
            return out;
        }
    }

    public static <T> Parsed<T> parse(String rawInput, List<Candidate<T>> candidates)
    {
        String raw = rawInput == null ? "" : rawInput.trim();
        if (raw.isEmpty()) {
            return new Parsed<>("", "", false, List.of(), List.of(), List.of());
        }

        StringBuilder clean = new StringBuilder(raw.length());
        StringBuilder nonMention = new StringBuilder(raw.length());
        List<Candidate<T>> ordered = new ArrayList<>();
        Set<String> seenKeys = new LinkedHashSet<>();
        List<String> unknown = new ArrayList<>();
        List<Span> spans = new ArrayList<>();

        int i = 0;
        int n = raw.length();
        while (i < n) {
            char ch = raw.charAt(i);
            if (ch == '@' && isValidTagStart(raw, i) && i + 1 < n) {
                char next = raw.charAt(i + 1);
                if (next == '"') {
                    int close = raw.indexOf('"', i + 2);
                    if (close > i + 2) {
                        String inside = raw.substring(i + 2, close).trim();
                        Candidate<T> matched = matchQuoted(inside, candidates);
                        if (matched != null) {
                            if (seenKeys.add(matched.key())) {
                                ordered.add(matched);
                            }
                            spans.add(new Span(i, close + 1, matched.name()));
                            clean.append(matched.name());
                        } else if (!inside.isEmpty()) {
                            unknown.add(inside);
                            clean.append(inside);
                        }
                        i = close + 1;
                        continue;
                    }
                } else if (!Character.isWhitespace(next)) {
                    String rest = raw.substring(i + 1);
                    MatchResult<T> mr = matchPrefix(rest, candidates);
                    if (mr != null) {
                        if (seenKeys.add(mr.candidate.key())) {
                            ordered.add(mr.candidate);
                        }
                        String surface = rest.substring(0, mr.length);
                        spans.add(new Span(i, i + 1 + mr.length, surface));
                        clean.append(mr.candidate.name());
                        i += 1 + mr.length;
                        continue;
                    } else {
                        int tokLen = tokenLength(rest);
                        if (tokLen > 0) {
                            String word = rest.substring(0, tokLen);
                            unknown.add(word);
                            clean.append('@').append(word);
                            i += 1 + tokLen;
                            continue;
                        }
                    }
                }
            }
            clean.append(ch);
            nonMention.append(ch);
            i++;
        }

        String cleaned = normalizeCleanText(clean.toString());
        boolean hasContent = containsLetterOrDigit(nonMention);
        return new Parsed<>(raw, cleaned, hasContent, List.copyOf(ordered), List.copyOf(unknown), List.copyOf(spans));
    }

    /** Если сообщение начиналось с "@Имя, привет" и стало "Имя, привет" — для 1-на-1 чата можно также убрать лидирующее обращение, а в середине фразы сохранить имя. */
    public static String stripLeadingSingleAddress(String rawText, Parsed<?> parsed)
    {
        if (parsed.mentions().size() == 1 && parsed.highlightedSpans().size() == 1) {
            Span sp = parsed.highlightedSpans().get(0);
            if (sp.start() == 0) {
                String tail = rawText.substring(sp.end()).replaceFirst("^[\\s,:!]+", "").trim();
                if (!tail.isEmpty()) return tail;
            }
        }
        return parsed.cleanText();
    }

    private static boolean isValidTagStart(String s, int idx)
    {
        if (idx == 0) return true;
        char prev = s.charAt(idx - 1);
        return !Character.isLetterOrDigit(prev) && prev != '_';
    }

    private record MatchResult<T>(Candidate<T> candidate, int length, boolean fullMatch) {}

    private static <T> Candidate<T> matchQuoted(String inside, List<Candidate<T>> candidates)
    {
        if (inside.isEmpty()) return null;
        Candidate<T> best = null;
        boolean bestFull = false;
        for (Candidate<T> c : candidates) {
            String name = c.name() == null ? "" : c.name().trim();
            if (name.isEmpty()) continue;
            boolean full = name.equalsIgnoreCase(inside);
            String first = name.split("\\s+", 2)[0];
            boolean firstMatch = !full && first.equalsIgnoreCase(inside);
            if (!full && !firstMatch) continue;
            if (best == null || isBetter(c, inside.length(), full, best, inside.length(), bestFull)) {
                best = c;
                bestFull = full;
            }
        }
        return best;
    }

    private static <T> MatchResult<T> matchPrefix(String rest, List<Candidate<T>> candidates)
    {
        Candidate<T> best = null;
        int bestLen = 0;
        boolean bestFull = false;

        for (Candidate<T> c : candidates) {
            String name = c.name() == null ? "" : c.name().trim();
            if (name.isEmpty()) continue;

            int fullLen = prefixWordMatch(rest, name);
            if (fullLen > 0) {
                if (best == null || isBetter(c, fullLen, true, best, bestLen, bestFull)) {
                    best = c;
                    bestLen = fullLen;
                    bestFull = true;
                }
                continue;
            }

            String first = name.split("\\s+", 2)[0];
            if (!first.isEmpty() && !first.equalsIgnoreCase(name)) {
                int firstLen = prefixWordMatch(rest, first);
                if (firstLen > 0 && (best == null || isBetter(c, firstLen, false, best, bestLen, bestFull))) {
                    best = c;
                    bestLen = firstLen;
                    bestFull = false;
                }
            }
        }

        return best == null ? null : new MatchResult<>(best, bestLen, bestFull);
    }

    private static int prefixWordMatch(String text, String target)
    {
        if (target.isEmpty() || text.length() < target.length()) return 0;
        if (!text.regionMatches(true, 0, target, 0, target.length())) return 0;
        if (text.length() == target.length()) return target.length();
        char boundary = text.charAt(target.length());
        return !Character.isLetterOrDigit(boundary) && boundary != '_' ? target.length() : 0;
    }

    private static <T> boolean isBetter(
            Candidate<T> cand, int len, boolean full,
            Candidate<T> curBest, int bestLen, boolean bestFull
    ) {
        if (len != bestLen) return len > bestLen;
        if (full != bestFull) return full;
        if (cand.preferred() != curBest.preferred()) return cand.preferred();
        return cand.distanceSqr() < curBest.distanceSqr();
    }

    private static int tokenLength(String rest)
    {
        int i = 0;
        while (i < rest.length()) {
            char c = rest.charAt(i);
            if (Character.isWhitespace(c) || ",:;!?.()[]\"'<>".indexOf(c) >= 0) break;
            i++;
        }
        return i;
    }

    private static boolean containsLetterOrDigit(CharSequence seq)
    {
        for (int i = 0; i < seq.length(); i++) {
            if (Character.isLetterOrDigit(seq.charAt(i))) return true;
        }
        return false;
    }

    private static String normalizeCleanText(String s)
    {
        return s.replaceAll("\\s{2,}", " ").trim();
    }
}
