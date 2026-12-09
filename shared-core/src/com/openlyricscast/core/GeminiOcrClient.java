package com.openlyricscast.core;

import com.openlyricscast.core.Models.Song;
import com.openlyricscast.core.Models.Stanza;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Extracts clean worship lyrics from photographed chord/lyric sheets using Gemini 3.8 Flash Interactions API.
 */
public final class GeminiOcrClient {

    private static final String INTERACTIONS_URL = "https://generativelanguage.googleapis.com/v1beta/interactions";
    private static final String MODEL_ID = "gemini-3.8-flash";
    private static final String API_REVISION = "2026-05-20";

    private GeminiOcrClient() {}

    public static Song extractFromSheetImage(String base64Image, String mimeType, String apiKey) throws IOException {
        return extractFromSheetImage(base64Image, mimeType, apiKey, INTERACTIONS_URL);
    }

    @SuppressWarnings("unchecked")
    public static Song extractFromSheetImage(String base64Image, String mimeType, String apiKey, String endpointUrl) throws IOException {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            throw new IOException(
                "Configure sua chave gratuita da API Gemini nas Configurações para ler fotos com IA, ou cole a letra/cifra no modo Texto."
            );
        }
        if (base64Image == null || base64Image.trim().isEmpty()) {
            throw new IOException("Nenhuma imagem recebida para leitura.");
        }
        String cleanMime = (mimeType == null || mimeType.trim().isEmpty()) ? "image/jpeg" : mimeType.trim();
        String targetUrl = (endpointUrl == null || endpointUrl.trim().isEmpty()) ? INTERACTIONS_URL : endpointUrl.trim();

        Map<String, Object> payload = buildRequestPayload(base64Image.trim(), cleanMime);
        String jsonBody = JsonUtil.stringify(payload);
        byte[] reqBytes = jsonBody.getBytes(StandardCharsets.UTF_8);

        int status;
        String respBody;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(targetUrl).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(45000);
            conn.setFixedLengthStreamingMode(reqBytes.length);
            conn.setRequestProperty("x-goog-api-key", apiKey.trim());
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Api-Revision", API_REVISION);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(reqBytes);
            }

            status = conn.getResponseCode();
            InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            respBody = readAll(in);
        } catch (SocketTimeoutException e) {
            throw new IOException("A IA demorou demais para responder (tempo esgotado). Verifique sua internet e tente novamente.");
        } catch (UnknownHostException e) {
            throw new IOException("Sem acesso à internet para consultar a IA Gemini. Verifique se o Wi-Fi tem conexão com a internet.");
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }

        if (status >= 400) {
            throw new IOException("Erro na API Gemini (" + status + "): " + extractErrorMessage(respBody));
        }

        Map<String, Object> resp = JsonUtil.parseObject(respBody);
        String interactionStatus = JsonUtil.getString(resp, "status", "");
        if ("failed".equalsIgnoreCase(interactionStatus) || "cancelled".equalsIgnoreCase(interactionStatus)) {
            Map<String, Object> errMap = JsonUtil.getMap(resp, "error");
            String msg = errMap != null
                ? JsonUtil.getString(errMap, "message", "")
                : "";
            if (msg.trim().isEmpty()) {
                msg = "A IA não concluiu a leitura da imagem (" + interactionStatus + ").";
            }
            throw new IOException(msg);
        }

        String outputText = extractOutputText(resp);
        if (outputText.isEmpty()) {
            throw new IOException("A IA não retornou texto extraído da imagem.");
        }

        // Strip possible markdown code fences if any
        String jsonOut = outputText.trim();
        if (jsonOut.startsWith("```")) {
            jsonOut = jsonOut.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```$", "").trim();
        }

        Map<String, Object> parsed = JsonUtil.parseObject(jsonOut);
        String title = JsonUtil.getString(parsed, "title", "Música da Folha").trim();
        String artist = JsonUtil.getString(parsed, "artist", "").trim();
        List<Object> rawStanzas = JsonUtil.getList(parsed, "stanzas");

        List<Stanza> cleanStanzas = new ArrayList<>();
        if (rawStanzas != null) {
            int verseNum = 1;
            for (Object item : rawStanzas) {
                if (!(item instanceof Map<?, ?>)) continue;
                Map<String, Object> st = (Map<String, Object>) item;
                String rawLabel = JsonUtil.getString(st, "label", "");
                String rawText = JsonUtil.getString(st, "text", "");
                // Run secondary deterministic cleaner so zero chords ever leak to the TV
                List<Stanza> subClean = LyricsCleaner.parseAndCleanToStanzas(rawText);
                for (Stanza sub : subClean) {
                    String finalLabel = (rawLabel != null && !rawLabel.trim().isEmpty())
                        ? LyricsCleaner.normalizeLabel(rawLabel)
                        : ("Verso " + (verseNum++));
                    cleanStanzas.add(new Stanza(UUID.randomUUID().toString(), finalLabel, sub.text));
                }
            }
        }

        if (cleanStanzas.isEmpty()) {
            throw new IOException("Não encontrei versos cantados legíveis nesta imagem.");
        }

        return new Song(
            UUID.randomUUID().toString(),
            title.isEmpty() ? "Música Escaneada" : title,
            artist,
            "camera_ai",
            true,
            System.currentTimeMillis(),
            cleanStanzas
        );
    }

    public static Map<String, Object> buildRequestPayload(String base64Image, String mimeType) {
        String prompt =
            "Você está lendo a foto de uma folha de música (impressa ou manuscrita) usada por um cantor em uma apresentação, culto ou encontro musical.\n"
            + "Extraia APENAS o título, artista/banda (se visível na folha, caso contrário vazio) e a LETRA CANTADA limpa, dividida em estrofes curtas (máximo 4 linhas por estrofe).\n"
            + "REGRAS OBRIGATÓRIAS:\n"
            + "1. REMOVA COMPLETAMENTE todas as cifras e acordes musicais (ex: G, Am7, C9, D/F#, Bb, F#m7, C7M), tablaturas, setas, tons ('Tom: G'), marcações instrumentais ('Intro', 'Solo', 'Interlúdio') e anotações do músico ('2x', 'sobe o tom', 'dedilhado', 'pausa').\n"
            + "2. Preserve exatamente as palavras cantadas em português (corrigindo apenas quebras de linha artificiais no meio de uma frase, se necessário).\n"
            + "3. Classifique cada estrofe em 'label' como 'Verso 1', 'Verso 2', 'Refrão', 'Ponte' ou 'Pré-Refrão'.";

        List<Object> input = new ArrayList<>();
        input.add(JsonUtil.mapOf("type", "text", "text", prompt));
        input.add(JsonUtil.mapOf("type", "image", "data", base64Image, "mime_type", mimeType));

        Map<String, Object> stanzaSchema = JsonUtil.mapOf(
            "type", "object",
            "properties", JsonUtil.mapOf(
                "label", JsonUtil.mapOf("type", "string", "description", "Ex: Verso 1, Refrão, Ponte"),
                "text", JsonUtil.mapOf("type", "string", "description", "Linhas cantadas da estrofe sem cifras ou anotações")
            ),
            "required", List.of("label", "text")
        );

        Map<String, Object> schema = JsonUtil.mapOf(
            "type", "object",
            "properties", JsonUtil.mapOf(
                "title", JsonUtil.mapOf("type", "string", "description", "Título da música"),
                "artist", JsonUtil.mapOf("type", "string", "description", "Artista ou ministério, ou vazio se não constar"),
                "stanzas", JsonUtil.mapOf("type", "array", "items", stanzaSchema)
            ),
            "required", List.of("title", "artist", "stanzas")
        );

        Map<String, Object> responseFormat = new LinkedHashMap<>();
        responseFormat.put("type", "text");
        responseFormat.put("mime_type", "application/json");
        responseFormat.put("schema", schema);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", MODEL_ID);
        payload.put("store", false);
        payload.put("input", input);
        payload.put("generation_config", JsonUtil.mapOf("thinking_level", "low"));
        payload.put("response_format", responseFormat);
        return payload;
    }

    @SuppressWarnings("unchecked")
    private static String extractOutputText(Map<String, Object> resp) {
        List<Object> steps = JsonUtil.getList(resp, "steps");
        if (steps != null) {
            for (int i = steps.size() - 1; i >= 0; i--) {
                if (!(steps.get(i) instanceof Map<?, ?>)) continue;
                Map<String, Object> step = (Map<String, Object>) steps.get(i);
                if (!"model_output".equals(JsonUtil.getString(step, "type", ""))) continue;
                List<Object> content = JsonUtil.getList(step, "content");
                if (content != null) {
                    StringBuilder sb = new StringBuilder();
                    for (Object partObj : content) {
                        if (!(partObj instanceof Map<?, ?>)) continue;
                        Map<String, Object> part = (Map<String, Object>) partObj;
                        if ("text".equals(JsonUtil.getString(part, "type", ""))) {
                            sb.append(JsonUtil.getString(part, "text", ""));
                        }
                    }
                    if (sb.length() > 0) return sb.toString();
                }
                String directText = JsonUtil.getString(step, "text", "");
                if (!directText.isEmpty()) return directText;
            }
        }
        // Fallback if top-level outputs array exists
        List<Object> outputs = JsonUtil.getList(resp, "outputs");
        if (outputs != null) {
            for (int i = outputs.size() - 1; i >= 0; i--) {
                if (!(outputs.get(i) instanceof Map<?, ?>)) continue;
                Map<String, Object> out = (Map<String, Object>) outputs.get(i);
                if ("text".equals(JsonUtil.getString(out, "type", ""))) {
                    return JsonUtil.getString(out, "text", "");
                }
            }
        }
        return "";
    }

    @SuppressWarnings("unchecked")
    public static String extractErrorMessage(String respBody) {
        if (respBody == null || respBody.trim().isEmpty()) {
            return "Resposta vazia da API.";
        }
        try {
            Object parsed = JsonUtil.parse(respBody);
            if (parsed instanceof Map<?, ?>) {
                String msg = extractMessageFromErrorMap((Map<String, Object>) parsed);
                if (msg != null && !msg.isEmpty()) return msg;
            } else if (parsed instanceof List<?>) {
                for (Object item : (List<?>) parsed) {
                    if (item instanceof Map<?, ?>) {
                        String msg = extractMessageFromErrorMap((Map<String, Object>) item);
                        if (msg != null && !msg.isEmpty()) return msg;
                    }
                }
            }
        } catch (Exception ignored) {}
        String trimmed = respBody.trim();
        return trimmed.length() > 240 ? trimmed.substring(0, 240) : trimmed;
    }

    private static String extractMessageFromErrorMap(Map<String, Object> m) {
        if (m == null) return "";
        Map<String, Object> err = JsonUtil.getMap(m, "error");
        if (err != null) {
            String msg = JsonUtil.getString(err, "message", "");
            if (!msg.trim().isEmpty()) return msg.trim();
        }
        String topMsg = JsonUtil.getString(m, "message", "");
        return topMsg.trim();
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream stream = in) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return baos.toString(StandardCharsets.UTF_8.name());
        }
    }
}
