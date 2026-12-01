@echo off
cd /d "%~dp0"
echo Enviando projeto Android (com suporte a tela desligada) para o GitHub (Pypipe)...
git init
git add -A
git commit -m "PyPipe Dub Android v3 - Suporte a tela desligada"
git branch -M main
git remote remove origin 2>nul
git remote add origin https://github.com/lucaslpds10/Pypipe.git
git push -u origin main --force
echo.
echo Pronto! Abra a aba Actions no GitHub para baixar o APK.
pause
