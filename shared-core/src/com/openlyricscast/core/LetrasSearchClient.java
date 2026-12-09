package com.openlyricscast.core;

import com.openlyricscast.core.Models.Song;
import com.openlyricscast.core.Models.Stanza;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Queries Letras.mus.br Solr, Lyrics.ovh full-text suggest, LRCLIB, and Vagalume for online lyrics.
 */
public final class LetrasSearchClient {

    private static final String USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36";

    private LetrasSearchClient() {}

    public static String sanitizeSearchQuery(String query) {
        if (query == null) return "";
        return query
            .replaceAll("[?!,.;:\"'()\\[\\]{}/\\\\*+~^|&\\-]+", " ")
            .replaceAll("\\s+", " ")
            .trim();
    }

    static String canonicalSongKey(String title, String artist) {
        String cleanTitle = title == null ? "" : title.replaceAll("\\([^)]*\\)|\\[[^\\]]*\\]", " ");
        String cleanArtist = artist == null ? "" : artist.replaceAll("\\([^)]*\\)|\\[[^\\]]*\\]", " ");
        return foldAscii(cleanTitle) + "|" + foldAscii(cleanArtist);
    }

    private static String foldAscii(String s) {
        if (s == null) return "";
        String nfd = Normalizer.normalize(s, Normalizer.Form.NFD)
            .replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
            .toLowerCase(Locale.ROOT);
        return nfd.replaceAll("[^a-z0-9]+", " ").replaceAll("\\s+", " ").trim();
    }

    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> search(String query) {
        String clean = sanitizeSearchQuery(query);
        if (clean.isEmpty()) {
            return new ArrayList<>();
        }

        final AtomicReference<List<Map<String, Object>>> letrasRef = new AtomicReference<>(Collections.emptyList());
        final AtomicReference<List<Map<String, Object>>> ovhRef = new AtomicReference<>(Collections.emptyList());
        final AtomicReference<List<Map<String, Object>>> lrclibRef = new AtomicReference<>(Collections.emptyList());

        Thread tLetras = new Thread(() -> letrasRef.set(searchLetrasSolr(clean)), "OpenLyricsSearch-Letras");
        Thread tOvh = new Thread(() -> ovhRef.set(searchLyricsOvhSuggest(clean)), "OpenLyricsSearch-Ovh");
        Thread tLrclib = new Thread(() -> lrclibRef.set(searchLrclib(clean)), "OpenLyricsSearch-Lrclib");
        tLetras.start();
        tOvh.start();
        tLrclib.start();

        try { tLetras.join(6500); } catch (InterruptedException ignored) {}
        try { tOvh.join(6500); } catch (InterruptedException ignored) {}
        try { tLrclib.join(6500); } catch (InterruptedException ignored) {}

        Map<String, Map<String, Object>> byCanon = new LinkedHashMap<>();
        Map<String, Integer> scores = new HashMap<>();
        String foldedQuery = foldAscii(clean);

        // 1. Letras.mus.br Solr hits
        List<Map<String, Object>> letrasHits = letrasRef.get();
        for (int i = 0; i < letrasHits.size(); i++) {
            Map<String, Object> item = letrasHits.get(i);
            String title = JsonUtil.getString(item, "title", "");
            String artist = JsonUtil.getString(item, "artist", "");
            String key = canonicalSongKey(title, artist);
            boolean isVariant = title.contains("(") || title.contains("[");
            int baseScore = Math.max(20, 100 - i * 8) - (isVariant ? 20 : 0);

            if (!byCanon.containsKey(key)) {
                byCanon.put(key, item);
                scores.put(key, baseScore);
            } else {
                scores.put(key, scores.get(key) + 25);
            }
        }

        // 2. Lyrics.ovh full-text snippet suggest hits (strong lyric body matcher)
        List<Map<String, Object>> ovhHits = ovhRef.get();
        Set<String> seenInOvh = new HashSet<>();
        for (int i = 0; i < ovhHits.size(); i++) {
            Map<String, Object> item = ovhHits.get(i);
            String title = JsonUtil.getString(item, "title", "");
            String artist = JsonUtil.getString(item, "artist", "");
            String key = canonicalSongKey(title, artist);
            if (!seenInOvh.add(key)) continue;

            int baseScore = Math.max(20, 96 - i * 8);
            if (byCanon.containsKey(key)) {
                // Cross-provider consensus boost!
                scores.put(key, scores.get(key) + 120);
                // Prefer clean non-parenthetical title if Letras returned a variant first
                Map<String, Object> existing = byCanon.get(key);
                String exTitle = JsonUtil.getString(existing, "title", "");
                if ((exTitle.contains("(") || exTitle.contains("[")) && !title.contains("(") && !title.contains("[")) {
                    existing.put("title", title);
                }
            } else {
                byCanon.put(key, item);
                scores.put(key, baseScore);
            }
        }

        // 3. LRCLIB hits (attaches cached plainLyrics and checks lyric body match)
        List<Map<String, Object>> lrcHits = lrclibRef.get();
        Set<String> seenInLrc = new HashSet<>();
        for (int i = 0; i < lrcHits.size(); i++) {
            Map<String, Object> item = lrcHits.get(i);
            String title = JsonUtil.getString(item, "title", "");
            String artist = JsonUtil.getString(item, "artist", "");
            String plain = JsonUtil.getString(item, "plainLyrics", "");
            String key = canonicalSongKey(title, artist);
            if (!seenInLrc.add(key)) continue;

            boolean isVariant = title.contains("(") || title.contains("[");
            int baseScore = Math.max(15, 86 - i * 6) - (isVariant ? 15 : 0);
            if (!foldedQuery.isEmpty() && foldAscii(plain).contains(foldedQuery)) {
                baseScore += 150;
            }

            if (byCanon.containsKey(key)) {
                Map<String, Object> existing = byCanon.get(key);
                if (JsonUtil.getString(existing, "plainLyrics", "").isEmpty() && !plain.isEmpty()) {
                    existing.put("plainLyrics", plain);
                }
                scores.put(key, scores.get(key) + 90);
            } else {
                byCanon.put(key, item);
                scores.put(key, baseScore);
            }
        }

        List<String> keys = new ArrayList<>(byCanon.keySet());
        keys.sort((a, b) -> Integer.compare(scores.get(b), scores.get(a)));

        List<Map<String, Object>> merged = new ArrayList<>();
        for (String k : keys) {
            merged.add(byCanon.get(k));
            if (merged.size() >= 15) break;
        }
        return merged;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> searchLetrasSolr(String cleanQuery) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            String encoded = URLEncoder.encode(cleanQuery, "UTF-8");
            String body = httpGet("https://solr.sscdn.co/letras/m1/?q=" + encoded + "&wt=json", 5500);
            int open = body.indexOf('(');
            int close = body.lastIndexOf(')');
            if (open >= 0 && close > open) {
                Map<String, Object> json = JsonUtil.parseObject(body.substring(open + 1, close));
                Map<String, Object> response = JsonUtil.getMap(json, "response");
                List<Object> docs = JsonUtil.getList(response, "docs");
                if (docs != null) {
                    for (Object obj : docs) {
                        if (!(obj instanceof Map<?, ?>)) continue;
                        Map<String, Object> doc = (Map<String, Object>) obj;
                        if (!"2".equals(JsonUtil.getString(doc, "t", ""))) continue;
                        String title = JsonUtil.getString(doc, "txt", "").trim();
                        String artist = JsonUtil.getString(doc, "art", "").trim();
                        String dns = JsonUtil.getString(doc, "dns", "").trim();
                        String slug = JsonUtil.getString(doc, "url", "").trim();
                        if (title.isEmpty() || dns.isEmpty() || slug.isEmpty()) continue;

                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("provider", "letras");
                        item.put("title", title);
                        item.put("artist", artist);
                        item.put("dns", dns);
                        item.put("slug", slug);
                        item.put("plainLyrics", "");
                        out.add(item);
                        if (out.size() >= 12) break;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> searchLyricsOvhSuggest(String cleanQuery) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            String encoded = URLEncoder.encode(cleanQuery, "UTF-8").replace("+", "%20");
            String body = httpGet("https://api.lyrics.ovh/suggest/" + encoded, 5500);
            Map<String, Object> json = JsonUtil.parseObject(body);
            List<Object> data = JsonUtil.getList(json, "data");
            if (data != null) {
                for (Object obj : data) {
                    if (!(obj instanceof Map<?, ?>)) continue;
                    Map<String, Object> row = (Map<String, Object>) obj;
                    String title = JsonUtil.getString(row, "title_short", JsonUtil.getString(row, "title", "")).trim();
                    Map<String, Object> artMap = JsonUtil.getMap(row, "artist");
                    String artist = artMap != null ? JsonUtil.getString(artMap, "name", "").trim() : "";
                    if (title.isEmpty()) continue;

                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("provider", "lyricsovh");
                    item.put("title", title);
                    item.put("artist", artist);
                    item.put("dns", "");
                    item.put("slug", "");
                    item.put("plainLyrics", "");
                    out.add(item);
                    if (out.size() >= 12) break;
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> searchLrclib(String cleanQuery) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            String encoded = URLEncoder.encode(cleanQuery, "UTF-8");
            String body = httpGet("https://lrclib.net/api/search?q=" + encoded, 5500);
            List<Object> items = JsonUtil.parseArray(body);
            for (Object obj : items) {
                if (!(obj instanceof Map<?, ?>)) continue;
                Map<String, Object> row = (Map<String, Object>) obj;
                String plain = JsonUtil.getString(row, "plainLyrics", "").trim();
                if (plain.isEmpty()) continue;
                String title = JsonUtil.getString(row, "trackName", JsonUtil.getString(row, "name", "")).trim();
                String artist = JsonUtil.getString(row, "artistName", "").trim();
                if (title.isEmpty()) continue;

                Map<String, Object> item = new LinkedHashMap<>();
                item.put("provider", "lrclib");
                item.put("title", title);
                item.put("artist", artist);
                item.put("dns", "");
                item.put("slug", "");
                item.put("plainLyrics", plain);
                out.add(item);
                if (out.size() >= 10) break;
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static Song fetchLyrics(
        String provider,
        String dns,
        String slug,
        String title,
        String artist,
        String cachedPlainLyrics
    ) throws IOException {
        String rawLyrics = null;
        String resolvedSource = provider == null || provider.isEmpty() ? "letras" : provider;

        // 1. Try Letras.mus.br page scrape when selected
        if ("letras".equals(resolvedSource) && dns != null && !dns.isEmpty() && slug != null && !slug.isEmpty()) {
            try {
                String html = httpGet("https://www.letras.mus.br/" + dns + "/" + slug + "/", 8000);
                rawLyrics = extractLetrasHtmlLyrics(html);
            } catch (Exception ignored) {
            }
        }

        // 2. Try cached LRCLIB plainLyrics if provided
        if ((rawLyrics == null || rawLyrics.trim().isEmpty()) && cachedPlainLyrics != null && !cachedPlainLyrics.trim().isEmpty()) {
            rawLyrics = cachedPlainLyrics;
            resolvedSource = "lrclib";
        }

        // 3. Fallback: live LRCLIB query by sanitized title + artist (then title alone)
        if (rawLyrics == null || rawLyrics.trim().isEmpty()) {
            for (String qRaw : new String[] {
                sanitizeSearchQuery((title == null ? "" : title) + " " + (artist == null ? "" : artist)),
                sanitizeSearchQuery(title == null ? "" : title)
            }) {
                if (qRaw.isEmpty()) continue;
                try {
                    String q = URLEncoder.encode(qRaw, "UTF-8");
                    String body = httpGet("https://lrclib.net/api/search?q=" + q, 7000);
                    List<Object> items = JsonUtil.parseArray(body);
                    for (Object obj : items) {
                        if (!(obj instanceof Map<?, ?>)) continue;
                        @SuppressWarnings("unchecked")
                        Map<String, Object> row = (Map<String, Object>) obj;
                        String plain = JsonUtil.getString(row, "plainLyrics", "").trim();
                        if (!plain.isEmpty()) {
                            rawLyrics = plain;
                            resolvedSource = "lrclib";
                            break;
                        }
                    }
                    if (rawLyrics != null && !rawLyrics.trim().isEmpty()) break;
                } catch (Exception ignored) {
                }
            }
        }

        // 4. Fallback: Lyrics.ovh v1 direct artist/title endpoint
        if ((rawLyrics == null || rawLyrics.trim().isEmpty())
            && title != null && !title.trim().isEmpty()
            && artist != null && !artist.trim().isEmpty()) {
            try {
                String artEnc = URLEncoder.encode(artist.trim(), "UTF-8").replace("+", "%20");
                String titEnc = URLEncoder.encode(title.trim(), "UTF-8").replace("+", "%20");
                String body = httpGet("https://api.lyrics.ovh/v1/" + artEnc + "/" + titEnc, 6500);
                Map<String, Object> json = JsonUtil.parseObject(body);
                String text = JsonUtil.getString(json, "lyrics", "").trim();
                if (!text.isEmpty()) {
                    rawLyrics = text;
                    resolvedSource = "lyricsovh";
                }
            } catch (Exception ignored) {
            }
        }

        // 5. Fallback: Vagalume public search.php
        if (rawLyrics == null || rawLyrics.trim().isEmpty()) {
            try {
                String url = "https://api.vagalume.com.br/search.php?art="
                    + URLEncoder.encode(artist == null ? "" : artist, "UTF-8")
                    + "&mus=" + URLEncoder.encode(title == null ? "" : title, "UTF-8");
                String body = httpGet(url, 6000);
                Map<String, Object> json = JsonUtil.parseObject(body);
                List<Object> mus = JsonUtil.getList(json, "mus");
                if (mus != null && !mus.isEmpty() && mus.get(0) instanceof Map<?, ?>) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> first = (Map<String, Object>) mus.get(0);
                    String text = JsonUtil.getString(first, "text", "").trim();
                    if (!text.isEmpty()) {
                        rawLyrics = text;
                        resolvedSource = "vagalume";
                    }
                }
            } catch (Exception ignored) {
            }
        }

        if (rawLyrics == null || rawLyrics.trim().isEmpty()) {
            throw new IOException("Não foi possível obter a letra dessa música no momento.");
        }

        List<Stanza> stanzas = LyricsCleaner.parseAndCleanToStanzas(rawLyrics);
        if (stanzas.isEmpty()) {
            throw new IOException("A letra retornada estava vazia após limpeza.");
        }

        return new Song(
            UUID.randomUUID().toString(),
            title == null || title.isEmpty() ? "Música" : title,
            artist == null ? "" : artist,
            resolvedSource,
            true,
            System.currentTimeMillis(),
            stanzas
        );
    }

    static String extractLetrasHtmlLyrics(String html) {
        if (html == null) return "";
        Matcher open = Pattern.compile("<div[^>]*class=\"[^\"]*(?:lyric-content|lyric-original|cnt-letra)[^\"]*\"[^>]*>").matcher(html);
        if (!open.find()) return "";

        int start = open.end();
        int depth = 1;
        int end = html.length();

        Matcher tagMatcher = Pattern.compile("<(/?)div\\b[^>]*>", Pattern.CASE_INSENSITIVE).matcher(html);
        tagMatcher.region(start, html.length());
        while (tagMatcher.find()) {
            boolean isClose = "/".equals(tagMatcher.group(1));
            if (isClose) {
                depth--;
                if (depth == 0) {
                    end = tagMatcher.start();
                    break;
                }
            } else {
                depth++;
            }
        }
        String inner = html.substring(start, end);
        inner = inner.replaceAll("(?is)<script[^>]*>.*?</script>", "");
        inner = inner.replaceAll("(?is)<style[^>]*>.*?</style>", "");
        inner = inner.replaceAll("(?is)<div[^>]*>.*?</div>", "");

        Matcher pMatcher = Pattern.compile("(?is)<p[^>]*>(.*?)</p>").matcher(inner);
        StringBuilder sb = new StringBuilder();
        while (pMatcher.find()) {
            String para = pMatcher.group(1);
            para = para.replaceAll("(?i)<br\\s*/?>", "\n");
            para = para.replaceAll("<[^>]+>", "");
            para = LyricsCleaner.decodeHtmlEntities(para).trim();
            if (!para.isEmpty()) {
                if (sb.length() > 0) sb.append("\n\n");
                sb.append(para);
            }
        }
        return sb.toString();
    }

    private static String httpGet(String urlStr, int timeoutMs) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8");
        conn.setRequestProperty("Accept-Language", "pt-BR,pt;q=0.9,en;q=0.8");

        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        if (in == null) {
            throw new IOException("HTTP " + code);
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            String body = baos.toString(StandardCharsets.UTF_8.name());
            if (code >= 400) {
                throw new IOException("HTTP " + code + ": " + body.substring(0, Math.min(200, body.length())));
            }
            return body;
        } finally {
            in.close();
            conn.disconnect();
        }
    }
}
