# PyPipe Dub Android v6

## Correções na v6
- **Cliente padrão primeiro:** mantém o comportamento da v4 onde já funcionava e só aciona clientes alternativos (`ios`, `tv_embedded`, `android`, `mweb`, `android_vr`) se o IP receber bloqueio anti-bot.
- **Proxy com cabeçalhos exatos (`/api/stream/<token>`):** repassa o `User-Agent` e headers originais do `yt-dlp`, eliminando o erro 403 / player travado em `0:00`.
- **Thumbnails corrigidas:** adicionado `referrerpolicy="no-referrer"` e fallback automático para `mqdefault.jpg`.
