@echo off
title Java P2P Torrent - Automated Self-Test Suite
cd /d "%~dp0"
call scripts\compile.bat
if errorlevel 1 (
    pause
    exit /b 1
)
echo.
java -cp out com.ds.torrent.tools.P2pTorrentSelfTest
echo.
pause
