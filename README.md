# PyPipe Dub Android v8 Pro

## Novidades da v8 Pro
- **Sincronia de voz e legenda corrigida (`normalize_cues`):** elimina sobreposições de tempo e junta fragmentos curtos das legendas do YouTube.
- **⚡ Auto-Sincronia de velocidade:** ajusta a velocidade da voz automaticamente ao tempo de cada legenda e à velocidade atual do vídeo (`0.75x` a `2x`).
- **🛡 Não cortar frases (Fila Inteligente nativa via `UtteranceProgressListener`):** o Android avisa exatamente quando a frase atual terminou, evitando cortes no meio e acelerando levemente a próxima frase se precisar alcançar o vídeo.
- **Antecipação de voz + ajuste fino de legenda:** compensa o atraso de largada do TTS (ajusta automaticamente para `+0.15s` em vozes Offline e `+0.45s` em vozes Online).
- **Mantido tudo da v7 Pro:** busca de até 200 vídeos, página do canal, player estilo YouTube (zoom, girar tela, tela cheia, volume), equalizador 5 bandas, player flutuante (PiP), mini player na tela de bloqueio e contorno anti-bot.

## Como compilar o APK no GitHub
1. Extraia este ZIP em uma pasta nova.
2. Execute **`subir_github.bat`** (envia direto para `lucaslpds10/Pypipe`).
3. Na aba **Actions** do GitHub, aguarde o build ficar verde e baixe **`PyPipe-Dub-APK`** em **Artifacts**.
