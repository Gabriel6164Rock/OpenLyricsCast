package com.openlyricscast.core;

import com.openlyricscast.core.Models.Stanza;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cleans raw lyrics, chord sheets (cifras), tabs, and stage notes into clean projection stanzas.
 */
public final class LyricsCleaner {

    private LyricsCleaner() {}

    // Case-sensitive chord token matcher (supports Brazilian notation: C7M, Bb9, D/F#, Am7(9), F#º)
    private static final Pattern CHORD_TOKEN = Pattern.compile(
        "^[\\[(]?[A-G][#b♯♭]?(?:m|maj|min|dim|aug|sus|add|M)?[0-9]{0,2}[+°º]?(?:\\([#b♯♭0-9mM,+\\-\\s]+\\))?(?:/[A-G][#b♯♭]?)?[\\])]?$"
    );

    private static final Pattern INLINE_BRACKET_CHORD = Pattern.compile(
        "\\[([A-G][#b♯♭]?(?:m|maj|min|dim|aug|sus|add|M)?[0-9]{0,2}[+°º]?(?:\\([#b♯♭0-9mM,+\\-\\s]+\\))?(?:/[A-G][#b♯♭]?)?)\\]"
    );

    private static final Pattern SECTION_MARKER_LINE = Pattern.compile(
        "^\\s*[\\[(]?((?:Pr[eé]-?)?(?:Refr[aã]o|Coro|Estribilho|Ponte|Bridge|Verso|Estrofe|Parte|Pre-?Chorus|Chorus|Verse|Final|Ending|Outro)(?:\\s*[0-9ªº]+)?)\\s*[\\])]?\\s*:?\\s*$",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern INLINE_SECTION_PREFIX = Pattern.compile(
        "^\\s*[\\[(]?((?:Pr[eé]-?)?(?:Refr[aã]o|Coro|Estribilho|Ponte|Bridge|Verso|Estrofe|Chorus|Verse)(?:\\s*[0-9ªº]+)?)\\s*[\\])]?\\s*:\\s*(.+)$",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern NON_LYRIC_LINE = Pattern.compile(
        "^\\s*(?:[\\[(]?(?:Intro(?:du[çc][aã]o)?|Solo|Interl[uú]dio|Instrumental|Passagem|Riff|Tab|Dedilhado|Obs(?:erva[çc][aã]o)?|Anota[çc][aã]o)[^\\]]*[\\])]?:?.*|"
        + "(?:Tom|Afina[çc][aã]o|Capo(?:traste)?|Compasso|BPM|Ritmo|Velocidade)\\s*:.*|"
        + "[eEBGDAE]\\s*\\|[-0-9hpb/~\\s\\|xX]+\\|?\\s*)$",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private static final Pattern REPEAT_LEADING = Pattern.compile(
        "^\\s*[\\[(]?(?:\\d+\\s*[xX]|[xX]\\s*\\d+)[\\])]?\\s*[:\\-]?\\s*"
    );

    private static final Pattern REPEAT_TRAILING = Pattern.compile(
        "\\s*[\\[(]?(?:\\d+\\s*[xX]|[xX]\\s*\\d+)[\\])]?\\s*$"
    );

    private static final Pattern NOISE_SYMBOL_ONLY = Pattern.compile("^[|\\-–—_/\\\\*~•·\\s]+$");

    private static final int MAX_LINES_PER_STANZA = 4;
    private static final int SPLIT_THRESHOLD_LINES = 5;

    public static List<Stanza> parseAndCleanToStanzas(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) {
            return new ArrayList<>();
        }
        String normalized = decodeHtmlEntities(rawText)
            .replace("\r\n", "\n")
            .replace('\r', '\n');

        String[] lines = normalized.split("\n", -1);
        List<RawBlock> blocks = new ArrayList<>();
        RawBlock current = new RawBlock(null);

        for (String rawLine : lines) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty()) {
                if (!current.lines.isEmpty()) {
                    blocks.add(current);
                    current = new RawBlock(null);
                }
                continue;
            }

            // Check explicit section header line like [Refrão] or Verso 1:
            Matcher secMatch = SECTION_MARKER_LINE.matcher(trimmed);
            if (secMatch.matches()) {
                if (!current.lines.isEmpty()) {
                    blocks.add(current);
                }
                current = new RawBlock(normalizeLabel(secMatch.group(1)));
                continue;
            }

            // Check inline prefix like "Refrão: Teu amor nunca me deixou"
            Matcher inlineSec = INLINE_SECTION_PREFIX.matcher(trimmed);
            if (inlineSec.matches()) {
                if (!current.lines.isEmpty()) {
                    blocks.add(current);
                }
                current = new RawBlock(normalizeLabel(inlineSec.group(1)));
                trimmed = inlineSec.group(2).trim();
            }

            if (NON_LYRIC_LINE.matcher(trimmed).matches()) {
                continue;
            }
            if (isChordOnlyLine(trimmed)) {
                continue;
            }

            String cleaned = cleanLyricLine(trimmed);
            if (!cleaned.isEmpty()) {
                current.lines.add(cleaned);
            }
        }
        if (!current.lines.isEmpty()) {
            blocks.add(current);
        }

        // Split oversized blocks (>5 lines) into 4-line projection-friendly chunks
        List<RawBlock> chunked = new ArrayList<>();
        for (RawBlock b : blocks) {
            if (b.lines.size() <= SPLIT_THRESHOLD_LINES) {
                chunked.add(b);
            } else {
                for (int i = 0; i < b.lines.size(); i += MAX_LINES_PER_STANZA) {
                    int end = Math.min(i + MAX_LINES_PER_STANZA, b.lines.size());
                    RawBlock sub = new RawBlock(b.explicitLabel);
                    sub.lines.addAll(b.lines.subList(i, end));
                    chunked.add(sub);
                }
            }
        }

        // Detect repeated unlabeled blocks to auto-tag as Refrão
        Map<String, Integer> freq = new HashMap<>();
        for (RawBlock b : chunked) {
            String fp = fingerprint(b.lines);
            if (!fp.isEmpty()) {
                freq.put(fp, freq.getOrDefault(fp, 0) + 1);
            }
        }

        List<Stanza> result = new ArrayList<>();
        int verseCounter = 1;
        for (RawBlock b : chunked) {
            String label = b.explicitLabel;
            if (label == null) {
                String fp = fingerprint(b.lines);
                if (freq.getOrDefault(fp, 0) >= 2 && b.lines.size() >= 2) {
                    label = "Refrão";
                } else {
                    label = "Verso " + (verseCounter++);
                }
            }
            String text = String.join("\n", b.lines);
            result.add(new Stanza(UUID.randomUUID().toString(), label, text));
        }
        return result;
    }

    public static String cleanLyricLine(String line) {
        if (line == null) return "";
        String s = INLINE_BRACKET_CHORD.matcher(line).replaceAll("");
        s = REPEAT_LEADING.matcher(s).replaceFirst("");
        s = REPEAT_TRAILING.matcher(s).replaceFirst("");
        s = s.replaceAll("\\s{2,}", " ").trim();
        if (NOISE_SYMBOL_ONLY.matcher(s).matches()) {
            return "";
        }
        // If inline stripping reduced the line to just leftover chords, discard it
        if (!s.isEmpty() && isChordOnlyLine(s)) {
            return "";
        }
        return s;
    }

    public static boolean isChordOnlyLine(String line) {
        if (line == null) return false;
        String trimmed = line.trim();
        if (trimmed.isEmpty()) return false;
        if (NOISE_SYMBOL_ONLY.matcher(trimmed).matches()) return true;

        String[] tokens = trimmed.split("\\s+");
        int meaningful = 0;
        int chordCount = 0;
        int decoratedChordCount = 0;
        int plainWordCount = 0;

        for (String rawTok : tokens) {
            String tok = rawTok.replaceAll("^[,;:.!?]+|[,;:.!?]+$", "");
            if (tok.isEmpty() || tok.equals("|") || tok.equals("/") || tok.equals("%") || tok.equals("-")) {
                continue;
            }
            if (tok.matches("^\\(?(\\d+[xX]|[xX]\\d+)\\)?$")) {
                continue;
            }
            meaningful++;
            if (CHORD_TOKEN.matcher(tok).matches()) {
                chordCount++;
                // Has accidental, chord extension, slash bass, or isn't single Portuguese article/conjunction "A"/"E"
                if (tok.length() > 1 || (!tok.equals("A") && !tok.equals("E"))) {
                    decoratedChordCount++;
                }
            } else {
                // Any real multi-letter word not matching chord notation
                if (tok.matches(".*[a-zà-ÿ]{2,}.*") || tok.length() >= 3) {
                    plainWordCount++;
                }
            }
        }

        if (meaningful == 0) return true;
        if (meaningful == 1 && chordCount == 1) {
            return decoratedChordCount == 1;
        }
        double ratio = (double) chordCount / meaningful;
        return ratio >= 0.65 && decoratedChordCount >= 1 && plainWordCount == 0;
    }

    public static String normalizeLabel(String rawLabel) {
        if (rawLabel == null || rawLabel.trim().isEmpty()) return "Estrofe";
        String low = rawLabel.trim().toLowerCase(Locale.ROOT);
        if (low.startsWith("pré") || low.startsWith("pre")) return "Pré-Refrão";
        if (low.startsWith("refr") || low.startsWith("coro") || low.startsWith("chorus") || low.startsWith("estrib")) {
            return "Refrão";
        }
        if (low.startsWith("ponte") || low.startsWith("bridge")) return "Ponte";
        if (low.startsWith("final") || low.startsWith("ending") || low.startsWith("outro")) return "Final";
        if (low.startsWith("verse") || low.startsWith("verso") || low.startsWith("estrofe") || low.startsWith("parte")) {
            String digits = rawLabel.replaceAll("[^0-9]", "");
            return digits.isEmpty() ? "Verso" : "Verso " + digits;
        }
        String t = rawLabel.trim();
        return Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    private static String fingerprint(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String l : lines) {
            sb.append(l.toLowerCase(Locale.ROOT).replaceAll("[^a-zà-ÿ0-9]", ""));
        }
        return sb.toString();
    }

    public static String decodeHtmlEntities(String text) {
        if (text == null) return "";
        String s = text
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">");
        Matcher num = Pattern.compile("&#(x?[0-9a-fA-F]+);").matcher(s);
        StringBuffer out = new StringBuffer();
        while (num.find()) {
            String code = num.group(1);
            try {
                int cp = code.startsWith("x") || code.startsWith("X")
                    ? Integer.parseInt(code.substring(1), 16)
                    : Integer.parseInt(code, 10);
                num.appendReplacement(out, Matcher.quoteReplacement(new String(Character.toChars(cp))));
            } catch (Exception ignored) {
                num.appendReplacement(out, Matcher.quoteReplacement(num.group(0)));
            }
        }
        num.appendTail(out);
        return out.toString();
    }

    private static final class RawBlock {
        final String explicitLabel;
        final List<String> lines = new ArrayList<>();

        RawBlock(String explicitLabel) {
            this.explicitLabel = explicitLabel;
        }
    }
}
