@echo off
title Java P2P Torrent - Standalone HTTP Tracker
cd /d "%~dp0"
call scripts\compile.bat
if errorlevel 1 (
    pause
    exit /b 1
)
java -cp out com.ds.torrent.tools.TrackerMain --port 6880 --open-browser
pause
