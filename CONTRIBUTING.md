# Guia de Contribuição — OpenLyrics Cast

Contribuições são muito bem-vindas!

## Fluxo Recomendado

1. Faça um fork e crie uma branch para sua alteração (`git checkout -b feat/minha-melhoria`).
2. Para testar rapidamente no PC sem precisar de Android TV:
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\run-preview.ps1
   ```
3. Compile os APKs e rode a suíte completa de testes (`OpenLyricsTestRunner`):
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\build-apks.ps1
   ```

## Regras de Privacidade no Git

Antes de enviar um Pull Request, garanta que você **não** incluiu:
- Chaves da API Gemini ou tokens pessoais.
- Arquivos `.keystore`, `.jks`, `.apk`, `preview-data/` ou caminhos locais absolutos da sua máquina.
