@echo off
cd /d "%~dp0"
gradle build
if errorlevel 1 (
  echo Derleme basarisiz. Yukaridaki hata mesajini kontrol et.
) else (
  echo JAR: build\libs\aesir-recorder-0.3.1.jar
)
pause
