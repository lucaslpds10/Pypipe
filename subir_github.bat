@echo off
cd /d "%~dp0"
echo Enviando PyPipe Dub Android v5 (Anti-Bot Multi-Cliente + Tela Desligada) para o GitHub...
git init
git add -A
git commit -m "PyPipe Dub Android v5 - Contorno anti-bot multi-cliente"
git branch -M main
git remote remove origin 2>nul
git remote add origin https://github.com/lucaslpds10/Pypipe.git
git push -u origin main --force
echo.
echo Pronto! Abra a aba Actions no GitHub para baixar o novo APK.
pause
