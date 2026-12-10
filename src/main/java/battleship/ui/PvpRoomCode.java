package battleship.ui;

import java.util.Locale;

/**
 * Encodes and decodes compact, typo-resistant PvP LAN Room Codes (and QR payloads)
 * containing the host IPv4 address and TCP port with CRC-8 verification.
 */
public final class PvpRoomCode {

    public static final String QR_PREFIX = "BS-PVP:";
    private static final String ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final int[] CHAR_TO_VAL = new int[128];

    static {
        java.util.Arrays.fill(CHAR_TO_VAL, -1);
        for (int i = 0; i < ALPHABET.length(); i++) {
            CHAR_TO_VAL[ALPHABET.charAt(i)] = i;
        }
        // Friendly typo aliases
        CHAR_TO_VAL['0'] = CHAR_TO_VAL['O'] >= 0 ? CHAR_TO_VAL['O'] : -1;
        CHAR_TO_VAL['1'] = -1;
        CHAR_TO_VAL['I'] = -1;
        CHAR_TO_VAL['O'] = -1;
    }

    public record DecodedEndpoint(String hostIp, int port, String roomCode) { }

    private PvpRoomCode() { }

    /** Encodes IPv4 + port into a formatted uppercase Room Code (7 chars for 192.168.x.y default ports, else 12 chars). */
    public static String encode(String hostIp, int port) {
        int safePort = (port > 0 && port <= 65535) ? port : CoopSession.DEFAULT_PORT;
        int[] octets = parseIpv4OrFallback(hostIp);

        // Compact 32-bit format (7 Base32 chars: XXXX-XXX) for 192.168.a.b & port 47589..47604
        if (octets[0] == 192 && octets[1] == 168
                && safePort >= CoopSession.DEFAULT_PORT && safePort < CoopSession.DEFAULT_PORT + 16) {
            int tagAndOffset = safePort - CoopSession.DEFAULT_PORT; // 0..15
            byte[] payload = new byte[] {
                    (byte) tagAndOffset,
                    (byte) octets[2],
                    (byte) octets[3]
            };
            int crc = crc8(payload);
            long packed = ((long) (payload[0] & 0xFF) << 24)
                    | ((long) (payload[1] & 0xFF) << 16)
                    | ((long) (payload[2] & 0xFF) << 8)
                    | (crc & 0xFFL);
            String raw = toBase32(packed, 7);
            return raw.substring(0, 4) + "-" + raw.substring(4);
        }

        // Universal 56-bit format (12 Base32 chars: XXXX-XXXX-XXXX) for any IPv4 + any TCP port
        byte[] payload = new byte[] {
                (byte) octets[0],
                (byte) octets[1],
                (byte) octets[2],
                (byte) octets[3],
                (byte) ((safePort >>> 8) & 0xFF),
                (byte) (safePort & 0xFF)
        };
        int crc = crc8(payload);
        long packed = 0L;
        for (byte b : payload) {
            packed = (packed << 8) | (b & 0xFFL);
        }
        packed = (packed << 8) | (crc & 0xFFL);
        String raw = toBase32(packed, 12);
        return raw.substring(0, 4) + "-" + raw.substring(4, 8) + "-" + raw.substring(8);
    }

    public static String toQrPayload(String hostIp, int port) {
        return QR_PREFIX + encode(hostIp, port);
    }

    /**
     * Decodes a QR payload ("BS-PVP:..."), encoded room code, or direct "ip[:port]" string.
     * Throws {@link IllegalArgumentException} if malformed or checksum fails.
     */
    public static DecodedEndpoint decode(String rawInput) {
        if (rawInput == null || rawInput.isBlank()) {
            throw new IllegalArgumentException("Vui lòng nhập Mã phòng hoặc địa chỉ IP:Port.");
        }
        String trimmed = rawInput.trim();
        if (trimmed.toUpperCase(Locale.ROOT).startsWith(QR_PREFIX)) {
            trimmed = trimmed.substring(QR_PREFIX.length()).trim();
            int pipe = trimmed.indexOf('|');
            if (pipe >= 0) trimmed = trimmed.substring(0, pipe).trim();
        }

        // Direct IP / IP:Port / localhost support
        if (trimmed.contains(".") || trimmed.contains(":") || trimmed.equalsIgnoreCase("localhost")) {
            String host = trimmed;
            int port = CoopSession.DEFAULT_PORT;
            int colon = trimmed.lastIndexOf(':');
            if (colon > 0 && colon < trimmed.length() - 1) {
                host = trimmed.substring(0, colon).trim();
                try {
                    port = Integer.parseInt(trimmed.substring(colon + 1).trim());
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException("Cổng mạng không hợp lệ.");
                }
                if (port <= 0 || port > 65535) {
                    throw new IllegalArgumentException("Cổng mạng phải từ 1 đến 65535.");
                }
            }
            if (host.isEmpty()) throw new IllegalArgumentException("Địa chỉ Host trống.");
            return new DecodedEndpoint(host, port, encode(host, port));
        }

        String cleaned = trimmed.toUpperCase(Locale.ROOT).replace("-", "").replace(" ", "");
        if (cleaned.length() == 7) {
            long val = fromBase32(cleaned);
            int b0 = (int) ((val >>> 24) & 0xFF);
            int b1 = (int) ((val >>> 16) & 0xFF);
            int b2 = (int) ((val >>> 8) & 0xFF);
            int crc = (int) (val & 0xFF);
            byte[] payload = new byte[] { (byte) b0, (byte) b1, (byte) b2 };
            if (crc8(payload) != crc || (b0 & 0xF0) != 0) {
                throw new IllegalArgumentException("Mã phòng không hợp lệ hoặc sai ký tự.");
            }
            String ip = "192.168." + b1 + "." + b2;
            int port = CoopSession.DEFAULT_PORT + (b0 & 0x0F);
            return new DecodedEndpoint(ip, port, cleaned.substring(0, 4) + "-" + cleaned.substring(4));
        }

        if (cleaned.length() == 12) {
            long val = fromBase32(cleaned);
            byte[] payload = new byte[6];
            for (int i = 0; i < 6; i++) {
                payload[i] = (byte) ((val >>> (48 - i * 8)) & 0xFF);
            }
            int crc = (int) (val & 0xFF);
            if (crc8(payload) != crc) {
                throw new IllegalArgumentException("Mã phòng 12 ký tự không hợp lệ hoặc sai ký tự.");
            }
            String ip = (payload[0] & 0xFF) + "." + (payload[1] & 0xFF) + "."
                    + (payload[2] & 0xFF) + "." + (payload[3] & 0xFF);
            int port = ((payload[4] & 0xFF) << 8) | (payload[5] & 0xFF);
            if (port <= 0) port = CoopSession.DEFAULT_PORT;
            return new DecodedEndpoint(ip, port,
                    cleaned.substring(0, 4) + "-" + cleaned.substring(4, 8) + "-" + cleaned.substring(8));
        }

        throw new IllegalArgumentException("Mã phòng phải gồm 7 hoặc 12 ký tự (hoặc dạng IP:Port).");
    }

    private static String toBase32(long value, int chars) {
        char[] out = new char[chars];
        long v = value;
        for (int i = chars - 1; i >= 0; i--) {
            out[i] = ALPHABET.charAt((int) (v & 31L));
            v >>>= 5;
        }
        return new String(out);
    }

    private static long fromBase32(String s) {
        long val = 0L;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            int digit = ch < CHAR_TO_VAL.length ? CHAR_TO_VAL[ch] : -1;
            if (digit < 0) {
                throw new IllegalArgumentException("Mã phòng chứa ký tự không hợp lệ: '" + ch + "'");
            }
            val = (val << 5) | (digit & 31L);
        }
        return val;
    }

    private static int crc8(byte[] data) {
        int crc = 0x5A;
        for (byte b : data) {
            crc ^= (b & 0xFF);
            for (int i = 0; i < 8; i++) {
                if ((crc & 0x80) != 0) crc = ((crc << 1) ^ 0x31) & 0xFF;
                else crc = (crc << 1) & 0xFF;
            }
        }
        return crc & 0xFF;
    }

    private static int[] parseIpv4OrFallback(String ip) {
        if (ip != null) {
            String[] parts = ip.trim().split("\\.");
            if (parts.length == 4) {
                try {
                    int[] out = new int[4];
                    for (int i = 0; i < 4; i++) {
                        int v = Integer.parseInt(parts[i]);
                        if (v < 0 || v > 255) throw new NumberFormatException();
                        out[i] = v;
                    }
                    return out;
                } catch (NumberFormatException ignored) {}
            }
        }
        return new int[] { 127, 0, 0, 1 };
    }
}
