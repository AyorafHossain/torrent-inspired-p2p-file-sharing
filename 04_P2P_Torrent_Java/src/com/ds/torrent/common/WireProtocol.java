package com.ds.torrent.common;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * BitTorrent-inspired binary Peer Wire Protocol codec (big-endian).
 * Byte-for-byte compatible with the Python P2P Torrent project!
 *
 * Handshake (72 bytes):
 *   [0]      1 byte  protocol header length (19)
 *   [1..19]  19 bytes "P2PTorrentProtocol1"
 *   [20..51] 32 bytes SHA-256 info_hash
 *   [52..71] 20 bytes peer_id (padded with NUL 0x00)
 *
 * Wire Messages:
 *   [0..3]   4-byte BE int length (0 = KEEP_ALIVE)
 *   [4]      1-byte msgId (0..8)
 *   [5..]    payload
 */
public final class WireProtocol {

    public static final byte[] PROTOCOL_HEADER = "P2PTorrentProtocol1".getBytes(StandardCharsets.US_ASCII); // 19 bytes
    public static final int HANDSHAKE_LEN = 1 + PROTOCOL_HEADER.length + 32 + 20; // 72 bytes
    public static final int MAX_WIRE_MSG = 1_048_576; // 1 MB guard

    public static final int MSG_CHOKE = 0;
    public static final int MSG_UNCHOKE = 1;
    public static final int MSG_INTERESTED = 2;
    public static final int MSG_NOT_INTERESTED = 3;
    public static final int MSG_HAVE = 4;
    public static final int MSG_BITFIELD = 5;
    public static final int MSG_REQUEST = 6;
    public static final int MSG_PIECE = 7;
    public static final int MSG_CANCEL = 8;

    public record Handshake(byte[] infoHash, String peerId) {
        public byte[] encode() {
            if (infoHash == null || infoHash.length != 32) {
                throw new IllegalArgumentException("infoHash must be 32 bytes");
            }
            byte[] out = new byte[HANDSHAKE_LEN];
            out[0] = (byte) PROTOCOL_HEADER.length;
            System.arraycopy(PROTOCOL_HEADER, 0, out, 1, PROTOCOL_HEADER.length);
            System.arraycopy(infoHash, 0, out, 20, 32);
            byte[] pidBytes = peerId.getBytes(StandardCharsets.UTF_8);
            System.arraycopy(pidBytes, 0, out, 52, Math.min(20, pidBytes.length));
            return out;
        }

        public static Handshake decode(byte[] raw) throws IOException {
            if (raw.length != HANDSHAKE_LEN) {
                throw new IOException("Invalid handshake length: " + raw.length);
            }
            int pLen = raw[0] & 0xFF;
            if (pLen != PROTOCOL_HEADER.length) {
                throw new IOException("Protocol header length mismatch: " + pLen);
            }
            for (int i = 0; i < PROTOCOL_HEADER.length; i++) {
                if (raw[1 + i] != PROTOCOL_HEADER[i]) {
                    throw new IOException("Protocol header mismatch");
                }
            }
            byte[] ih = Arrays.copyOfRange(raw, 20, 52);
            int end = 72;
            while (end > 52 && raw[end - 1] == 0) {
                end--;
            }
            String pid = new String(raw, 52, end - 52, StandardCharsets.UTF_8);
            return new Handshake(ih, pid);
        }
    }

    public record WireMessage(int msgId, byte[] payload) {
    }

    public record BlockRequest(int index, int begin, int length) {
    }

    public record PieceBlock(int index, int begin, byte[] data) {
    }

    private WireProtocol() {
    }

    public static Handshake readHandshake(DataInputStream in) throws IOException {
        byte[] buf = new byte[HANDSHAKE_LEN];
        in.readFully(buf);
        return Handshake.decode(buf);
    }

    public static void writeHandshake(DataOutputStream out, Handshake hs) throws IOException {
        out.write(hs.encode());
        out.flush();
    }

    /** Returns null for KEEP_ALIVE (length == 0), or a decoded WireMessage. */
    public static WireMessage readMessage(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len == 0) {
            return null;
        }
        if (len < 0 || len > MAX_WIRE_MSG) {
            throw new IOException("Invalid wire frame length: " + len);
        }
        int msgId = in.readUnsignedByte();
        byte[] payload = new byte[len - 1];
        if (payload.length > 0) {
            in.readFully(payload);
        }
        return new WireMessage(msgId, payload);
    }

    public static byte[] encodeKeepAlive() {
        return new byte[]{0, 0, 0, 0};
    }

    public static byte[] encodeSimple(int msgId) {
        return ByteBuffer.allocate(5).order(ByteOrder.BIG_ENDIAN)
                .putInt(1).put((byte) msgId).array();
    }

    public static byte[] encodeHave(int pieceIndex) {
        return ByteBuffer.allocate(9).order(ByteOrder.BIG_ENDIAN)
                .putInt(5).put((byte) MSG_HAVE).putInt(pieceIndex).array();
    }

    public static byte[] encodeBitfield(byte[] bitfield) {
        return ByteBuffer.allocate(5 + bitfield.length).order(ByteOrder.BIG_ENDIAN)
                .putInt(1 + bitfield.length).put((byte) MSG_BITFIELD).put(bitfield).array();
    }

    public static byte[] encodeRequest(int index, int begin, int length) {
        return ByteBuffer.allocate(17).order(ByteOrder.BIG_ENDIAN)
                .putInt(13).put((byte) MSG_REQUEST).putInt(index).putInt(begin).putInt(length).array();
    }

    public static byte[] encodeCancel(int index, int begin, int length) {
        return ByteBuffer.allocate(17).order(ByteOrder.BIG_ENDIAN)
                .putInt(13).put((byte) MSG_CANCEL).putInt(index).putInt(begin).putInt(length).array();
    }

    public static byte[] encodePiece(int index, int begin, byte[] block) {
        return ByteBuffer.allocate(13 + block.length).order(ByteOrder.BIG_ENDIAN)
                .putInt(9 + block.length).put((byte) MSG_PIECE).putInt(index).putInt(begin).put(block).array();
    }

    public static int decodeHave(byte[] payload) throws IOException {
        if (payload.length != 4) throw new IOException("Invalid HAVE payload");
        return ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN).getInt();
    }

    public static BlockRequest decodeRequestOrCancel(byte[] payload) throws IOException {
        if (payload.length != 12) throw new IOException("Invalid REQUEST/CANCEL payload");
        ByteBuffer b = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        return new BlockRequest(b.getInt(), b.getInt(), b.getInt());
    }

    public static PieceBlock decodePiece(byte[] payload) throws IOException {
        if (payload.length < 8) throw new IOException("Invalid PIECE payload");
        ByteBuffer b = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        int idx = b.getInt();
        int begin = b.getInt();
        byte[] data = Arrays.copyOfRange(payload, 8, payload.length);
        return new PieceBlock(idx, begin, data);
    }
}
