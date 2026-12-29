@echo off
title Java P2P Torrent - Live 4-Peer Swarm Visualizer
cd /d "%~dp0"
call scripts\compile.bat
if errorlevel 1 (
    pause
    exit /b 1
)
echo Launching 4-Peer Live Swarm Visualizer...
start "" javaw -cp out com.ds.torrent.ui.SwarmVisualizerFrame
exit /b 0
