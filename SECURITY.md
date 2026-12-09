# Política de Segurança — OpenLyrics Cast

## Endurecimento Aplicado

1. **Bloqueio de Backup (`android:allowBackup="false"`):** impede que preferências locais do app Mobile (incluindo a chave opcional da API Gemini salva pelo usuário) ou dados da TV sejam exportados via `adb backup` ou backup automático em nuvem.
2. **Isolamento da WebView (`shouldOverrideUrlLoading`):**
   - No **Mobile**, a WebView bloqueia qualquer navegação fora de `file:///android_asset/`, protegendo a interface `@JavascriptInterface` (`OpenLyricsBridge`) contra conteúdo web externo.
   - Na **TV**, a WebView restringe a navegação apenas ao servidor local `http://127.0.0.1:`.
3. **Proteção contra Exaustão de Recursos (`LyricsTvServer`):** o servidor HTTP/WebSocket embarcado usa `ThreadPoolExecutor` limitado com fila finita e limite de `16 MB` para payloads HTTP e `8 MB` para frames WebSocket.
4. **Sanitização de UI & SVG:** renderizações dinâmicas usam `textContent` ou `escapeHtml()`, e o SVG do QR Code passa por validação estrutural antes de ser inserido no DOM.
5. **`ContentProvider` Restrito (`PhotoCaptureProvider`):** `android:exported="false"`, servindo apenas o arquivo temporário fixo `cache/ocr_capture.jpg` sem risco de *path traversal*.

## Limites de Confiança e Recomendações de Rede

- **Rede Wi-Fi Local Confiável:** por design, o pareamento via QR Code na porta `8765` (HTTP/WS) e a descoberta/atalho UDP na porta `8766` não exigem login ou senha para que qualquer participante da reunião possa controlar ou consultar letras rapidamente.
  - **Nunca exponha as portas `8765` ou `8766` da Android TV diretamente para a internet** (sem Port Forwarding no roteador).
  - Utilize apenas em redes Wi-Fi confiáveis (casa, igreja, sala de reunião).
- **Chave da API Gemini (OCR opcional):** a chave informada em **Ajustes** fica salva apenas no aparelho do usuário e é enviada via **HTTPS** diretamente para `generativelanguage.googleapis.com` com `"store": false` no payload. Se você usa o controle web pelo navegador de outro aparelho e envia uma foto para `/api/ocr`, a chave trafega na rede local até a TV para que esta realize a chamada HTTPS.

## Reportando Vulnerabilidades

Caso encontre algum problema de segurança, abra uma **Issue** responsável no repositório descrevendo o cenário sem expor dados sensíveis ou explorar terceiros.
