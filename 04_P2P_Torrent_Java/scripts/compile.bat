@echo off
setlocal
cd /d "%~dp0.."

where javac >nul 2>nul
if errorlevel 1 (
    echo [ERROR] Java JDK ^(javac^) was not found on PATH.
    echo Please install OpenJDK 17 or newer and try again.
    exit /b 1
)

if not exist out mkdir out

echo Compiling Java 17 P2P Torrent project...
javac -encoding UTF-8 -sourcepath src -d out ^
    src\com\ds\torrent\ui\SwarmVisualizerFrame.java ^
    src\com\ds\torrent\ui\ShareWizardApp.java ^
    src\com\ds\torrent\tools\TrackerMain.java ^
    src\com\ds\torrent\tools\MakeTorrentMain.java ^
    src\com\ds\torrent\tools\PeerMain.java ^
    src\com\ds\torrent\tools\P2pTorrentSelfTest.java

if errorlevel 1 (
    echo [ERROR] Compilation failed!
    exit /b 1
)

echo [OK] Compiled cleanly into out\
exit /b 0
