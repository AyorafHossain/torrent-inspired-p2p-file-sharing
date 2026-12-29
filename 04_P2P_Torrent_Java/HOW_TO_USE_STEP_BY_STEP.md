# Java 17 Peer-to-Peer (P2P) Torrent File Sharing System — Beginner Step-by-Step Guide

Welcome! This is the **100% pure Java 17** version of the BitTorrent-style Peer-to-Peer (P2P) Torrent File Sharing System (zero external JAR files, zero `pip` installs, zero terminal commands needed).

> **Bonus Superpower — Wire-Compatible with the Python Version!**
> This Java implementation speaks the **exact same `.p2ptorrent` format, canonical SHA-256 `info_hash`, HTTP Tracker API (`/announce`, `/scrape`, `/swarms`), and 72-byte binary TCP wire protocol (`P2PTorrentProtocol1`)** as `04_P2P_Torrent_Python`. That means **a Java laptop can seed a file and a Python laptop can download it (and vice versa) in the same live swarm!**

---

## Quick Map of Double-Click Launchers

| File to Double-Click | What It Does | When to Use It |
| :--- | :--- | :--- |
| **`1_START_VISUAL_SWARM_DEMO.bat`** | Opens the **4-Peer Live Swarm Visualizer** (Tracker + 2 Split Seeders + 2 Leechers) | **Best for solo demo & showing your teacher in class!** |
| **`2_SHARE_OR_DOWNLOAD_FILE.bat`** | Opens the **Point-and-Click Share / Download Wizard** | **Best for transferring real files between 2+ laptops on Wi-Fi/LAN** |
| **`3_START_TRACKER_ONLY.bat`** | Starts only the HTTP Tracker on port `6880` and opens its live web dashboard | When one computer acts as a dedicated Tracker |
| **`4_RUN_AUTOMATED_TESTS.bat`** | Runs all **8 automated verification tests (`J-00` through `J-07`)** | Proves chunking, SHA-256 ban, crash resume, zero-seeder swarm, and tiny files |

---

## Demo 1 — Solo 1-Click Visual Swarm Demo (On 1 Laptop)

1. Double-click **`1_START_VISUAL_SWARM_DEMO.bat`**.
2. The first time you run it, it compiles automatically in ~2 seconds and opens the dark **Live 4-Peer Swarm Visualizer**.
3. Watch what happens automatically:
   - **Seeder-A (`:6881`)** starts with only the **first half** of the 1 MB file (pieces `0..7` — 50%).
   - **Seeder-B (`:6882`)** starts with only the **second half** (pieces `8..15` — 50%).
   - **Leecher-1 (`:6883`)** and **Leecher-2 (`:6884`)** start completely empty (`0%`).
   - **Neither initial seeder has 100% of the file!** Watch all 4 peers discover each other through the HTTP tracker (`:6880`), turn gray tiles → amber (downloading) → emerald green (SHA-256 verified), and finish at **100% Verified Seeders**!
4. **Show off live Fault Tolerance (Teacher Favorite!):**
   - Tick **`Inject Corrupt Pieces (15%)`**.
   - Click **`Start / Restart 4-Peer Demo`**.
   - Watch red `[BAD_PIECE]` warnings appear in the live log whenever `Seeder-A` sends a tampered block — the receivers automatically reject the bad SHA-256 hash, re-fetch a clean copy, and still finish **100% bit-for-bit verified**!
5. Click **`Open Tracker Web UI`** to show your teacher the live auto-refreshing browser dashboard (`http://127.0.0.1:6880/swarms`).

---

## Demo 2 — Share Any Real File Between 2+ Laptops (Same Wi-Fi / Hotspot)

### On Laptop 1 (The Sharer / Seeder)
1. Connect both laptops to the same Wi-Fi or mobile hotspot.
2. Double-click **`2_SHARE_OR_DOWNLOAD_FILE.bat`**.
3. Stay on the **`Share a File (Host Seeder)`** tab:
   - Click **`Browse File...`** and choose any file (PDF, slides, ZIP, video, etc.).
   - Check that **`Your Wi-Fi / LAN IP`** shows your real Wi-Fi IP (e.g. `192.168.1.25`).
   - Leave Tracker Port `6880` and Seeder Peer Port `6881` as default.
   - Click **`Create .p2ptorrent & Start Seeding`**.
   - If Windows Firewall pops up, check **Private networks** and click **Allow access**.
4. Click **`Open Folder`** to see the tiny `<filename>.p2ptorrent` file inside `shared_torrents\`.
5. Send that small `.p2ptorrent` file to your teammates (WhatsApp, Telegram, USB drive, or shared folder).

### On Laptop 2, 3, 4 (The Downloaders / Leechers)
1. Double-click **`2_SHARE_OR_DOWNLOAD_FILE.bat`** (works on **Java** OR **Python**!).
2. Click the **`Download a File (Join Swarm)`** tab:
   - Click **`Choose .p2ptorrent...`** and pick the `.p2ptorrent` file from Laptop 1.
   - Click **`Join Swarm & Start Downloading`**.
3. Watch the piece tiles fill up in real time! Even while downloading, Laptop 2 immediately broadcasts `HAVE` messages and helps upload verified pieces to Laptop 3 and Laptop 4!
4. When done, click **`Open Folder`** — your verified file is inside `downloads\`.

---

## Demo 3 — Bonus Cross-Language Swarm (Java ↔ Python!)

Want to really impress your lab instructor?
1. On **Laptop 1**, run **`04_P2P_Torrent_Java\2_SHARE_OR_DOWNLOAD_FILE.bat`** and share a file (Java Tracker + Java Seeder).
2. On **Laptop 2**, run **`04_P2P_Torrent_Python\2_SHARE_OR_DOWNLOAD_FILE.bat`** and open that exact `.p2ptorrent` file (Python Leecher).
3. The Python peer connects directly to the Java tracker and downloads pieces over the binary TCP wire protocol directly from the Java seeder — and verifies 100% identical SHA-256!
4. Works in reverse too (Python Tracker + Seeder → Java Leecher)!

---

## Top 5 Viva Questions & Confident Answers

1. **Q: Does the actual file data pass through the HTTP Tracker?**
   **A:** No! The tracker (`TrackerServer.java`) is strictly a lightweight peer-discovery directory (`/announce`, `/scrape`, `/swarms`). All actual file chunks travel **directly Peer-to-Peer over TCP sockets** using our 72-byte handshake + big-endian length-prefixed binary wire protocol (`WireProtocol.java`).

2. **Q: How do you prevent corrupted or malicious peers from ruining a downloaded file?**
   **A:** Every `64 KB` piece has its SHA-256 hash stored inside the `.p2ptorrent` metainfo file. Before writing a completed piece to disk, `PieceManager.java` computes its SHA-256 digest. Any mismatch is immediately rejected; after **3 strikes**, `PeerNode.java` bans the malicious peer, disconnects it, and purges any incomplete partial buffers that peer contributed to (`purgeIncompleteFromPeer`) so honest peers are never falsely blamed.

3. **Q: What piece-selection and choking algorithms did you implement?**
   **A:** `PieceScheduler.java` implements **Rarest-First** (prioritizing pieces owned by the fewest peers so rare pieces replicate quickly across the swarm), **In-Progress Priority** (finishing started pieces fast to advertise `HAVE`), and **Endgame Mode** (duplicating the last <= 5% of blocks across peers and sending `CANCEL` as soon as the first copy arrives). `ChokeManager.java` implements **Tit-for-Tat** (unchoking the top 3 fastest reciprocators + 1 optimistic unchoke rotated every 10 seconds).

4. **Q: What happens if a laptop crashes or loses Wi-Fi halfway through a download?**
   **A:** After every verified piece, `PieceManager.java` atomically updates `<file>.bitfield.json` alongside `<file>.part`. On restart, it re-reads each claimed piece from `.part` and **re-verifies its SHA-256 hash** before resuming only the missing or tampered pieces!

5. **Q: How do your Java and Python P2P Torrent apps interoperate with each other?**
   **A:** Both compute the exact same canonical SHA-256 `info_hash` over sorted-key compact JSON of the `info` dictionary, expose identical HTTP tracker JSON responses, pad 20-byte `peer_id` fields with NUL (`0x00`) bytes, and frame all 9 wire messages (`CHOKE`..`CANCEL`) in big-endian 4-byte length + 1-byte ID format.
