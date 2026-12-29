package com.ds.torrent.tools;

import com.ds.torrent.common.TorrentMeta;

import java.nio.file.Path;

/**
 * CLI tool to create a .p2ptorrent metainfo file from any local file.
 */
public final class MakeTorrentMain {

    public static void main(String[] args) throws Exception {
        Path source = null;
        String announce = "http://127.0.0.1:6880/announce";
        int pieceLength = TorrentMeta.DEFAULT_PIECE_LENGTH;
        int blockLength = TorrentMeta.DEFAULT_BLOCK_LENGTH;
        Path out = null;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--file" -> { if (i + 1 < args.length) source = Path.of(args[++i]); }
                case "--announce" -> { if (i + 1 < args.length) announce = args[++i]; }
                case "--piece-length" -> { if (i + 1 < args.length) pieceLength = Integer.parseInt(args[++i]); }
                case "--block-length" -> { if (i + 1 < args.length) blockLength = Integer.parseInt(args[++i]); }
                case "--out" -> { if (i + 1 < args.length) out = Path.of(args[++i]); }
                default -> { }
            }
        }

        if (source == null) {
            System.err.println("Usage: MakeTorrentMain --file <path> [--announce <url>] [--piece-length 65536] [--out <file.p2ptorrent>]");
            System.exit(2);
        }

        TorrentMeta meta = TorrentMeta.createAndSave(source, announce, pieceLength, blockLength, out);
        Path saved = out != null ? out : source.resolveSibling(source.getFileName().toString() + ".p2ptorrent");
        System.out.println("Created .p2ptorrent : " + saved.toAbsolutePath());
        System.out.println("  File Name         : " + meta.getFileName() + " (" + meta.getFileSize() + " bytes)");
        System.out.println("  Pieces            : " + meta.getNumPieces() + " x " + meta.getPieceLength() + " bytes");
        System.out.println("  info_hash         : " + meta.getInfoHashHex());
        System.out.println("  file_sha256       : " + meta.getFileSha256());
    }
}
