@echo off
title Java P2P Torrent - Share or Download Any File
cd /d "%~dp0"
call scripts\compile.bat
if errorlevel 1 (
    pause
    exit /b 1
)
echo Launching Point-and-Click Share / Download Wizard...
start "" javaw -cp out com.ds.torrent.ui.ShareWizardApp
exit /b 0
