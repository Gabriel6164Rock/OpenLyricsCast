<p align="center">
  <img src="docs/images/banner.png" alt="OpenLyrics Cast Banner" width="100%" />
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android%20TV%20%26%20Mobile-8.0%2B%20(API%2026--34)-14C8FF?style=for-the-badge&logo=android&logoColor=white" alt="Android 8+" />
  <img src="https://img.shields.io/badge/Java-11%20Puro-0095FF?style=for-the-badge&logo=openjdk&logoColor=white" alt="Java 11" />
  <img src="https://img.shields.io/badge/WebSocket%20%2B%20UDP-Tempo%20Real-22C55E?style=for-the-badge" alt="WebSocket + UDP" />
  <img src="https://img.shields.io/badge/Licen%C3%A7a-MIT-0C287A?style=for-the-badge" alt="MIT License" />
</p>

**OpenLyrics Cast** é um sistema completo e aberto para projeção de letras ao vivo via **Wi-Fi local**, sem depender de notebook conectado por cabo HDMI. Basta instalar o app na **Android TV / TV Box** e controlar de qualquer **celular Android**, **iPhone** ou navegador na mesma rede.

> **Privacidade por padrão:** nenhuma chave de API, IP fixo ou keystore privada está incluída no código. As músicas ficam salvas localmente na sua TV e a chave da API Gemini (opcional, apenas para leitura de folhas por foto) é configurada por cada usuário direto no aparelho.

---

## Capturas de Tela

<table>
  <tr>
    <td align="center" width="66%">
      <img src="docs/images/tv-idle.png" alt="Tela de Espera OpenLyrics Cast TV" width="100%" /><br />
      <sub><b>Tela da TV em espera com QR Code de pareamento Wi-Fi instantâneo</b></sub><br /><br />
      <img src="docs/images/tv-live.png" alt="Projeção Ao Vivo na TV" width="100%" /><br />
      <sub><b>Projeção ao vivo em 60fps com indicação da estrofe atual e prévia da próxima linha</b></sub>
    </td>
    <td align="center" width="34%">
      <img src="docs/images/mobile-remote.png" alt="Controle Mobile OpenLyrics Cast" width="280" /><br />
      <sub><b>Controle Mobile com monitor Mini-TV, fila de estrofes, reordenação e barra para uma mão</b></sub>
    </td>
  </tr>
</table>

---

## Como Funciona

1. **App Android TV (`OpenLyricsCast-TV.apk`):** roda na TV / TV Box, mantém a tela ligada, armazena o banco de músicas (`songs_db.json`), hospeda o servidor HTTP + WebSocket (`porta 8765`) + UDP (`porta 8766`) + mDNS (`_openlyricscast._tcp.`) e gera o **QR Code** de conexão rápida.
2. **App Android Mobile (`OpenLyricsCast-Mobile.apk`):** descobre a TV automaticamente na rede Wi-Fi, mantém fila de repertório offline-first (sincroniza com a TV ao conectar), busca letras online (**Letras.mus.br**, **LRCLIB** e **Lyrics.ovh**), limpa cifras automaticamente e captura fotos de folhas para OCR via **Gemini Flash**.
3. **Controle Web (iPhone / Navegador):** aponte a câmera para o QR Code na tela da TV (ou abra `http://<IP-DA-TV>:8765/`) para usar exatamente o mesmo controle sem instalar nenhum app.

---

## Recursos Principais

- **Sincronização Multi-Celular em Tempo Real:** vários celulares podem conectar à mesma TV simultaneamente via WebSocket + atalho UDP de baixa latência (`OLC_CMD|`).
- **Busca Online Multi-Provedor:** busque por título, artista ou trecho da letra (inclusive com pontuação/acentos).
- **Limpador Determinístico de Cifras:** cole textos de sites de cifras ou WhatsApp e o `LyricsCleaner` remove acordes (`G`, `Am7`, `D/F#`, `C7M`), tablaturas e marcações (`Intro`, `Tom:`, `2x`), dividindo em blocos prontos para projeção.
- **Leitura de Folha de Papel com IA (Opcional):** fotografe folhas impressas ou manuscritas; a IA extrai apenas a letra limpa em estrofes.
- **Modos de Tela & Controle por Controle Remoto:** alterne entre **Ao Vivo**, **Oração** e **Telão**, ajuste tamanho da fonte (`A-` / `A+`), pule direto para o **Refrão** e navegue com o D-pad da TV.

---

## Instalação Rápida (APKs)

1. Baixe `OpenLyricsCast-TV.apk` e `OpenLyricsCast-Mobile.apk` na aba [**Releases**](../../releases).
2. Instale `OpenLyricsCast-TV.apk` na sua Android TV / TV Box (via pendrive, ADB ou aplicativo de transferência).
3. Instale `OpenLyricsCast-Mobile.apk` nos celulares Android (no iPhone ou outro navegador, basta ler o QR Code na tela da TV).
4. Conecte TV e celulares no mesmo Wi-Fi.
5. *(Opcional)* Para usar **Ler Papel** por foto, gere uma chave gratuita em [Google AI Studio](https://aistudio.google.com/) e cole em **Ajustes** no controle.

---

## Testar no PC sem Android TV (Preview Desktop)

Você pode rodar o servidor da TV direto no computador para testar no navegador ou pelo celular no mesmo Wi-Fi:

```powershell
powershell -ExecutionPolicy Bypass -File .\run-preview.ps1
```

Abra no navegador:
- **Tela da TV:** `http://127.0.0.1:8765/tv`
- **Controle Remoto:** `http://127.0.0.1:8765/remote`

---

## Segurança e Privacidade

O projeto conta com proteções aplicadas para uso seguro em rede local confiável:
- `android:allowBackup="false"` nos apps TV e Mobile (protege a chave Gemini opcional armazenada localmente).
- `WebViewClient` com allowlist estrita de URLs nos apps Mobile (`file:///android_asset/`) e TV (`http://127.0.0.1:`), impedindo exposição da ponte `OpenLyricsBridge` a páginas externas.
- Pool de threads limitado no servidor local (`LyricsTvServer`) e validação defensiva de SVG para o QR Code.

Consulte todos os detalhes e limites de confiança de rede em [**SECURITY.md**](SECURITY.md).

---

## Como Compilar do Zero e Rodar os Testes

### Pré-requisitos
- **Java JDK 11+** (`javac`, `keytool`)
- **Android SDK** (`platforms/android-34+/android.jar` e `build-tools` com `aapt2`, `d8.jar`, `zipalign`, `apksigner.jar`)
- **Python 3** (para gerar ícones e banner Android TV em `tools/generate_assets.py`)

### Build + Testes Automatizados

```powershell
powershell -ExecutionPolicy Bypass -File .\build-apks.ps1
```

Ou especificando um diretório de toolchain:

```powershell
powershell -ExecutionPolicy Bypass -File .\build-apks.ps1 -ToolchainDir "C:\caminho\para\android-toolchain"
```

O script executa o `OpenLyricsTestRunner` (**7/7** testes unitários e de integração: JSON UTF-8, limpeza de cifras, matriz QR ISO, WebSocket multi-cliente, dedup UDP/WS, busca online e stub OCR) e gera os APKs verificados em:
- `dist/OpenLyricsCast-TV.apk`
- `dist/OpenLyricsCast-Mobile.apk`

### Assinatura de Release (Opcional)

```powershell
powershell -ExecutionPolicy Bypass -File .\build-apks.ps1 `
  -KeystorePath "C:\chaves\release.keystore" `
  -KeyAlias "meu-alias" `
  -StorePass "senha-keystore" `
  -KeyPass "senha-chave"
```

Também aceita as variáveis `OPENLYRICS_KEYSTORE`, `OPENLYRICS_KEY_ALIAS`, `OPENLYRICS_STORE_PASS` e `OPENLYRICS_KEY_PASS`.

---

## Documentação Adicional

- [**Arquitetura Técnica**](docs/ARCHITECTURE.md)
- [**Política de Segurança**](SECURITY.md)
- [**Guia de Contribuição**](CONTRIBUTING.md)
- [**Licença MIT**](LICENSE)
