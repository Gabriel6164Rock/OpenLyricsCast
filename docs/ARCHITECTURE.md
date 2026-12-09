# Arquitetura — OpenLyrics Cast

## Visão Geral dos Componentes

```mermaid
flowchart TB
    subgraph TV["Android TV / TV Box (tv-app)"]
        TVACT["tv/MainActivity\n(D-pad + NsdManager _openlyricscast._tcp.)"]
        SRV["LyricsTvServer\n(HTTP :8765 + WebSocket + UDP :8766)"]
        REPO["SongRepository\n(songs_db.json)"]
        QR["QrSvgGenerator\n(ISO/IEC 18004 SVG)"]
        TVUI["WebView tv.html\n(Idle / Live / Prayer)"]
        TVACT --> SRV
        SRV --> REPO
        SRV --> QR
        TVACT --> TVUI
    end

    subgraph MOB["Celular Android (mobile-app)"]
        MACT["mobile/MainActivity\n(OpenLyricsBridge + PhotoCaptureProvider)"]
        DISC["LanDiscovery\n(mDNS + UDP + /24 Ping)"]
        SRCH["LetrasSearchClient\n(Letras / Lyrics.ovh / LRCLIB)"]
        CLEAN["LyricsCleaner\n(Anti-Cifras)"]
        OCR["GeminiOcrClient\n(HTTPS Interactions API)"]
        MUI["WebView remote.html"]
        MACT --> DISC
        MACT --> SRCH
        MACT --> CLEAN
        MACT --> OCR
        MACT --> MUI
    end

    WEB["iPhone / Navegador\n(QR Code -> http://IP:8765/)"]

    MUI <-->|"HTTP REST + WebSocket + UDP OLC_CMD"| SRV
    WEB <-->|"HTTP REST + WebSocket"| SRV
```

## Protocolo de Descoberta & Baixa Latência

- **Descoberta LAN (`LanDiscovery`):** combina em paralelo `NsdManager` (`_openlyricscast._tcp.`), broadcast UDP (`OLC_DISCOVER` -> `OLC_TV|<ip>|<port>|<groupName>` na porta `8766`) e varredura HTTP `/api/ping` na sub-rede `/24`.
- **Projeção em Dupla Via com Deduplicação:** no app Android Mobile, toques de troca de estrofe disparam simultaneamente via UDP (`OLC_CMD|`) e WebSocket com `cmdId` único; o `LyricsTvServer` aplica o primeiro que chegar e descarta duplicatas na janela recente, atualizando a TV em milissegundos.
