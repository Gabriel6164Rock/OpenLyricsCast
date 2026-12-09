package com.openlyricscast.core;

import com.openlyricscast.core.Models.Song;
import com.openlyricscast.core.Models.Stanza;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Thread-safe persistent repository of worship songs stored on the TV box.
 * Any phone joining the same Wi-Fi immediately receives this shared library.
 */
public final class SongRepository {

    private final File storageFile;
    private final List<Song> songs = new ArrayList<>();
    private String groupName = "Meu Grupo";

    public SongRepository(File storageFile) {
        this.storageFile = storageFile;
        load();
    }

    public synchronized List<Song> getAllSongs() {
        List<Song> copy = new ArrayList<>(songs.size());
        for (Song s : songs) {
            copy.add(s);
        }
        return copy;
    }

    public synchronized Song findById(String id) {
        if (id == null || id.isEmpty()) return null;
        for (Song s : songs) {
            if (id.equals(s.id)) return s;
        }
        return null;
    }

    public synchronized String getGroupName() {
        return groupName;
    }

    public synchronized void setGroupName(String groupName) {
        if (groupName != null && !groupName.trim().isEmpty()) {
            this.groupName = groupName.trim();
            save();
        }
    }

    public synchronized Song upsertSong(Song incoming) {
        if (incoming.id == null || incoming.id.isEmpty()) {
            incoming.id = UUID.randomUUID().toString();
        }
        incoming.updatedAt = System.currentTimeMillis();
        for (int i = 0; i < songs.size(); i++) {
            if (songs.get(i).id.equals(incoming.id)) {
                songs.set(i, incoming);
                save();
                return incoming;
            }
        }
        songs.add(0, incoming);
        save();
        return incoming;
    }

    public synchronized boolean setInSetlist(String id, boolean inSetlist) {
        Song s = findById(id);
        if (s == null) return false;
        s.inSetlist = inSetlist;
        s.updatedAt = System.currentTimeMillis();
        save();
        return true;
    }

    public synchronized boolean deleteSong(String id) {
        for (int i = 0; i < songs.size(); i++) {
            if (songs.get(i).id.equals(id)) {
                songs.remove(i);
                save();
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private void load() {
        if (storageFile != null && storageFile.exists()) {
            try {
                String raw = readFile(storageFile);
                Map<String, Object> root = JsonUtil.parseObject(raw);
                groupName = JsonUtil.getString(root, "groupName", "Meu Grupo");
                List<Object> list = JsonUtil.getList(root, "songs");
                songs.clear();
                if (list != null) {
                    for (Object obj : list) {
                        if (obj instanceof Map<?, ?>) {
                            songs.add(Song.fromMap((Map<String, Object>) obj));
                        }
                    }
                }
                return;
            } catch (Exception ignored) {
            }
        }
        seedDefaults();
        save();
    }

    private void seedDefaults() {
        songs.clear();
        long now = System.currentTimeMillis();
        songs.add(new Song(
            "seed-porque-ele-vive",
            "Porque Ele Vive",
            "Hinário / Clássico",
            "manual",
            true,
            now,
            Arrays.asList(
                new Stanza("s1", "Verso 1", "Deus enviou Seu Filho amado\nPra perdoar, pra me salvar\nNa cruz morreu por meu pecado\nMas ressurgiu e vivo com o Pai está"),
                new Stanza("s2", "Refrão", "Porque Ele vive, posso crer no amanhã\nPorque Ele vive, temor não há\nMas eu bem sei, eu sei, que a minha vida\nEstá nas mãos do meu Jesus, que vivo está"),
                new Stanza("s3", "Verso 2", "E quando, enfim, chegar a hora\nEm que a morte enfrentarei\nSem medo, então, terei vitória\nVerei na glória, o meu Jesus, que vivo está")
            )
        ));
        songs.add(new Song(
            "seed-castelo-forte",
            "Castelo Forte",
            "Clássico Cristão",
            "manual",
            true,
            now - 1000,
            Arrays.asList(
                new Stanza("c1", "Verso 1", "Castelo forte é nosso Deus\nEspada e bom escudo\nCom Seu poder defende os Seus\nEm todo transe agudo"),
                new Stanza("c2", "Refrão", "Com força e com furor\nNos tenta o violador\nCom arte e com poder\nIgual não há na terra"),
                new Stanza("c3", "Verso 2", "A força nossa nada faz\nSozinhos nós perdemos\nMas nosso Deus socorro traz\nE nEle venceremos")
            )
        ));
        songs.add(new Song(
            "seed-quao-grande-es-tu",
            "Grandioso És Tu",
            "Hinário Tradicional",
            "manual",
            false,
            now - 2000,
            Arrays.asList(
                new Stanza("g1", "Verso 1", "Senhor meu Deus, quando eu, maravilhado\nContemplo a Tua imensa criação\nA terra e o mar e o céu todo estrelado\nMe vêm falar da Tua perfeição"),
                new Stanza("g2", "Refrão", "Então minh'alma canta a Ti, Senhor\nGrandioso és Tu! Grandioso és Tu!\nEntão minh'alma canta a Ti, Senhor\nGrandioso és Tu! Grandioso és Tu!")
            )
        ));
    }

    private void save() {
        if (storageFile == null) return;
        File parent = storageFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("groupName", groupName);
        List<Object> list = new ArrayList<>(songs.size());
        for (Song s : songs) {
            list.add(s.toMap());
        }
        root.put("songs", list);
        String json = JsonUtil.stringify(root);

        File tmp = new File(storageFile.getParentFile(), storageFile.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(json.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } catch (IOException ignored) {
            return;
        }
        if (storageFile.exists()) {
            storageFile.delete();
        }
        tmp.renameTo(storageFile);
    }

    private static String readFile(File file) throws IOException {
        try (FileInputStream fis = new FileInputStream(file)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return baos.toString(StandardCharsets.UTF_8.name());
        }
    }
}
