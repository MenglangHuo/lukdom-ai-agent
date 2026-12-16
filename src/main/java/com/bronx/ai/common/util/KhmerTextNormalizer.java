package com.bronx.ai.common.util;

import java.text.BreakIterator;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared Unicode normalization, script-detection, and grapheme-safe boundary utilities
 * supporting Khmer ({@code U+1780..U+17FF}, {@code U+19E0..U+19FF}) and mixed Khmer+English text.
 */
public final class KhmerTextNormalizer {

    private static final Locale KHMER_LOCALE = Locale.forLanguageTag("km-KH");
    private static final char KHMER_COENG = '\u17D2';
    private static final Pattern MULTI_ZWSP = Pattern.compile("\u200B{2,}");
    private static final Pattern JOINERS_AND_BOM = Pattern.compile("[\uFEFF\u200C\u200D]");
    private static final Pattern SPACE_LIKE = Pattern.compile("[\u00A0\u2007\u202F]");

    private KhmerTextNormalizer() {}

    /**
     * Normalizes line endings, NBSP spaces, BOM/joiners, and Unicode NFC ordering while
     * collapsing duplicate zero-width spaces used for Khmer word wrapping.
     */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String unified = raw.replace("\r\n", "\n").replace('\r', '\n');
        unified = SPACE_LIKE.matcher(unified).replaceAll(" ");
        unified = JOINERS_AND_BOM.matcher(unified).replaceAll("");
        unified = MULTI_ZWSP.matcher(unified).replaceAll("\u200B");
        return Normalizer.normalize(unified, Normalizer.Form.NFC).strip();
    }

    /**
     * Normalizes text and strips zero-width spaces so content hashes, embeddings,
     * and intent classifiers behave consistently across Word/PDF exports and live chat input.
     */
    public static String normalizeForMatching(String raw) {
        String normalized = normalize(raw);
        if (normalized.isEmpty()) {
            return "";
        }
        return normalized.replace("\u200B", "").strip();
    }

    public static boolean isKhmerCodePoint(int cp) {
        return (cp >= 0x1780 && cp <= 0x17FF) || (cp >= 0x19E0 && cp <= 0x19FF);
    }

    public static boolean containsKhmer(CharSequence text) {
        if (text == null) {
            return false;
        }
        for (int i = 0; i < text.length(); ) {
            int cp = Character.codePointAt(text, i);
            if (isKhmerCodePoint(cp)) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    public static int countKhmerChars(CharSequence text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = Character.codePointAt(text, i);
            if (isKhmerCodePoint(cp)) {
                count += Character.charCount(cp);
            }
            i += Character.charCount(cp);
        }
        return count;
    }

    /**
     * Returns the fraction of non-whitespace characters belonging to the Khmer Unicode blocks.
     */
    public static double khmerRatio(CharSequence text) {
        if (text == null || text.isEmpty()) {
            return 0.0;
        }
        int nonWhitespace = 0;
        int khmer = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = Character.codePointAt(text, i);
            if (!Character.isWhitespace(cp) && cp != '\u200B') {
                nonWhitespace++;
                if (isKhmerCodePoint(cp)) {
                    khmer++;
                }
            }
            i += Character.charCount(cp);
        }
        return nonWhitespace == 0 ? 0.0 : (double) khmer / nonWhitespace;
    }

    /**
     * Adjusts {@code proposedIndex} backwards to the nearest grapheme-cluster boundary so
     * Khmer coeng subscripts ({@code \u17D2}), dependent vowels, signs, and surrogate pairs are never split.
     */
    public static int snapSafeEnd(String text, int proposedIndex, int minIndex) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int clamped = Math.clamp(proposedIndex, 0, text.length());
        int floor = Math.clamp(minIndex, 0, clamped);
        if (clamped == text.length() || clamped == 0) {
            return clamped;
        }

        BreakIterator it = BreakIterator.getCharacterInstance(KHMER_LOCALE);
        it.setText(text);
        int candidate = it.isBoundary(clamped) ? clamped : it.preceding(clamped);
        while (candidate > floor && !isClusterSplitSafe(text, candidate)) {
            int prev = it.preceding(candidate);
            if (prev == BreakIterator.DONE || prev < floor) {
                break;
            }
            candidate = prev;
        }
        return candidate >= floor ? candidate : clamped;
    }

    /**
     * Adjusts an overlap start index forwards to a safe grapheme-cluster start.
     */
    public static int snapSafeStart(String text, int proposedStart, int maxIndex) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int ceil = Math.clamp(maxIndex, 0, text.length());
        int clamped = Math.clamp(proposedStart, 0, ceil);
        if (clamped == 0 || clamped == text.length()) {
            return clamped;
        }

        BreakIterator it = BreakIterator.getCharacterInstance(KHMER_LOCALE);
        it.setText(text);
        int candidate = it.isBoundary(clamped) ? clamped : it.following(clamped);
        while (candidate != BreakIterator.DONE && candidate < ceil && !isClusterSplitSafe(text, candidate)) {
            candidate = it.following(candidate);
        }
        return (candidate != BreakIterator.DONE && candidate <= ceil) ? candidate : clamped;
    }

    private static boolean isClusterSplitSafe(String text, int idx) {
        if (idx <= 0 || idx >= text.length()) {
            return true;
        }
        char prev = text.charAt(idx - 1);
        char next = text.charAt(idx);
        if (Character.isHighSurrogate(prev) && Character.isLowSurrogate(next)) {
            return false;
        }
        if (prev == KHMER_COENG) {
            return false;
        }
        int nextType = Character.getType(next);
        if (nextType == Character.NON_SPACING_MARK
                || nextType == Character.COMBINING_SPACING_MARK
                || nextType == Character.ENCLOSING_MARK) {
            return false;
        }
        return !(next >= '\u17B6' && next <= '\u17D3') && next != '\u17DD';
    }
}
