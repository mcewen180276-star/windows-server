@echo off
cd /d "%~dp0"
where javaw.exe >nul 2>nul
if errorlevel 1 (
  echo Java 17 or newer is required for this launcher.
  echo Alternatively use the GitHub Actions portable Windows app with Java bundled.
  pause
  exit /b 1
)
start "" javaw.exe -Djava.net.preferIPv4Stack=true -Xmx768m -jar "%~dp0MyMediaServer.jar"
