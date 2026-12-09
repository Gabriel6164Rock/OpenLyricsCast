package com.openlyricscast.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Domain data models for OpenLyrics Cast projection and song library.
 */
public final class Models {

    private Models() {}

    public static final class Stanza {
        public String id;
        public String label;
        public String text;

        public Stanza() {}

        public Stanza(String id, String label, String text) {
            this.id = (id == null || id.isEmpty()) ? UUID.randomUUID().toString() : id;
            this.label = label == null ? "Estrofe" : label;
            this.text = text == null ? "" : text;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("label", label);
            m.put("text", text);
            return m;
        }

        public static Stanza fromMap(Map<String, Object> m) {
            return new Stanza(
                JsonUtil.getString(m, "id", UUID.randomUUID().toString()),
                JsonUtil.getString(m, "label", "Estrofe"),
                JsonUtil.getString(m, "text", "")
            );
        }
    }

    public static final class Song {
        public String id;
        public String title;
        public String artist;
        public String source; // "letras", "lrclib", "camera_ai", "manual"
        public boolean inSetlist;
        public long updatedAt;
        public List<Stanza> stanzas = new ArrayList<>();

        public Song() {}

        public Song(String id, String title, String artist, String source, boolean inSetlist, long updatedAt, List<Stanza> stanzas) {
            this.id = (id == null || id.isEmpty()) ? UUID.randomUUID().toString() : id;
            this.title = title == null ? "" : title.trim();
            this.artist = artist == null ? "" : artist.trim();
            this.source = source == null ? "manual" : source;
            this.inSetlist = inSetlist;
            this.updatedAt = updatedAt <= 0 ? System.currentTimeMillis() : updatedAt;
            if (stanzas != null) {
                this.stanzas = new ArrayList<>(stanzas);
            }
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("title", title);
            m.put("artist", artist);
            m.put("source", source);
            m.put("inSetlist", inSetlist);
            m.put("updatedAt", updatedAt);
            List<Object> list = new ArrayList<>(stanzas.size());
            for (Stanza s : stanzas) {
                list.add(s.toMap());
            }
            m.put("stanzas", list);
            return m;
        }

        @SuppressWarnings("unchecked")
        public static Song fromMap(Map<String, Object> m) {
            List<Stanza> stanzas = new ArrayList<>();
            List<Object> raw = JsonUtil.getList(m, "stanzas");
            if (raw != null) {
                for (Object item : raw) {
                    if (item instanceof Map<?, ?>) {
                        stanzas.add(Stanza.fromMap((Map<String, Object>) item));
                    }
                }
            }
            return new Song(
                JsonUtil.getString(m, "id", UUID.randomUUID().toString()),
                JsonUtil.getString(m, "title", "Sem título"),
                JsonUtil.getString(m, "artist", ""),
                JsonUtil.getString(m, "source", "manual"),
                JsonUtil.getBoolean(m, "inSetlist", true),
                JsonUtil.getLong(m, "updatedAt", System.currentTimeMillis()),
                stanzas
            );
        }
    }

    public static final class ProjectionState {
        public static final String MODE_IDLE = "IDLE";
        public static final String MODE_LIVE = "LIVE";
        public static final String MODE_PRAYER = "PRAYER";

        public String mode = MODE_IDLE;
        public String activeSongId = "";
        public int activeStanzaIndex = 0;
        public double fontScale = 1.0;
        public String groupName = "Meu Grupo";

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("mode", mode);
            m.put("activeSongId", activeSongId);
            m.put("activeStanzaIndex", activeStanzaIndex);
            m.put("fontScale", fontScale);
            m.put("groupName", groupName);
            return m;
        }

        public static double clampFontScale(double v) {
            return Math.max(0.7, Math.min(1.5, Math.round(v * 20.0) / 20.0));
        }
    }
}
