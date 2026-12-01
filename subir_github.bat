@echo off
cd /d "%~dp0"
echo Enviando projeto Android completo para o GitHub (Pypipe-Dub2)...
git init
git add -A
git commit -m "Subir projeto Android PyPipe Dub completo"
git branch -M main
git remote remove origin 2>nul
git remote add origin https://github.com/lucaslpds10/Pypipe-Dub2.git
git push -u origin main --force
echo.
echo Pronto! Abra a aba Actions no GitHub para baixar o APK.
pause
