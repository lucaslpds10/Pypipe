@echo off
cd /d "%~dp0"
echo Enviando PyPipe Dub Android v6 (Proxy Corrigido + Anti-Bot + Thumbnails) para o GitHub...
git init
git add -A
git commit -m "PyPipe Dub Android v6 - Proxy com headers exatos e fallback anti-bot"
git branch -M main
git remote remove origin 2>nul
git remote add origin https://github.com/lucaslpds10/Pypipe.git
git push -u origin main --force
echo.
echo Pronto! Abra a aba Actions no GitHub para baixar o novo APK.
pause
