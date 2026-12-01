@echo off
cd /d "%~dp0"
echo Enviando PyPipe Dub Android v4 (Modo Video com tela desligada) para o GitHub...
git init
git add -A
git commit -m "PyPipe Dub Android v4 - Modo Video funcionando com tela desligada"
git branch -M main
git remote remove origin 2>nul
git remote add origin https://github.com/lucaslpds10/Pypipe.git
git push -u origin main --force
echo.
echo Pronto! Abra a aba Actions no GitHub para baixar o novo APK.
pause
