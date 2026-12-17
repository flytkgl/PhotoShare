package app.photoshare;

import java.util.Arrays;
import java.util.BitSet;

/** Read-only NFC Forum Type 4 Tag with a single NDEF file. */
final class NdefTag {
    static final String AID = "D2760000850101";
    static final String LEGACY_AID = "D2760000850100";
    private static final byte[] APPLICATION_ID = aidBytes(AID);
    private static final byte[] LEGACY_APPLICATION_ID = aidBytes(LEGACY_AID);
    private static final int FILE_SIZE = 512;
    private static final int CAPABILITY_FILE_ID = 0xe103;
    private static final int NDEF_FILE_ID = 0xe104;
    private static final int OK = 0x9000;
    private static final byte[] CAPABILITY_FILE = {
            0, 15,      // Container length.
            0x20,       // Type 4 Tag mapping version 2.0.
            0, 0x3b,    // 59 data bytes per read, keeping each reply short.
            0, 0x34,    // Maximum command data length.
            4, 6, (byte) (NDEF_FILE_ID >> 8), (byte) NDEF_FILE_ID,
            (byte) (FILE_SIZE >> 8), (byte) FILE_SIZE,
            0, (byte) 0xff  // Public read access, write disabled.
    };
    private static final byte[] LEGACY_CAPABILITY_FILE = CAPABILITY_FILE.clone();
    static {
        LEGACY_CAPABILITY_FILE[2] = 0x10;
    }

    private final byte[] messageFile = new byte[FILE_SIZE];
    private final int messageEnd;
    private final Runnable onLinkRead;
    private final BitSet readBytes = new BitSet();
    private boolean reported;
    private boolean applicationSelected;
    private byte[] capabilityFile = CAPABILITY_FILE;
    private byte[] selectedFile;

    NdefTag(byte[] message, Runnable onLinkRead) {
        if (message.length > FILE_SIZE - 2) throw new IllegalArgumentException("NDEF message is too long");
        this.onLinkRead = onLinkRead;
        messageEnd = 2 + message.length;
        messageFile[0] = (byte) (message.length >> 8);
        messageFile[1] = (byte) message.length;
        System.arraycopy(message, 0, messageFile, 2, message.length);
    }

    private void reset() {
        readBytes.clear();
        reported = false;
        applicationSelected = false;
        capabilityFile = CAPABILITY_FILE;
        selectedFile = null;
    }

    byte[] process(byte[] command) {
        if (command == null || command.length < 4) return status(0x6700);
        if (command[0] != 0) return status(0x6e00);
        return switch (command[1] & 0xff) {
            case 0xa4 -> select(command);
            case 0xb0 -> read(command);
            case 0xd6 -> status(0x6982);
            default -> status(0x6d00);
        };
    }

    private byte[] select(byte[] command) {
        if (command.length < 5) return status(0x6700);
        int length = command[4] & 0xff;
        int end = 5 + length;
        if (command.length != end && (command.length != end + 1 || command[end] != 0)) {
            return status(0x6700);
        }
        if (command[3] != 0 && command[3] != 0x0c) return status(0x6a86);

        if (command[2] == 4) {
            reset();
            byte[] aid = Arrays.copyOfRange(command, 5, end);
            boolean legacy = Arrays.equals(aid, LEGACY_APPLICATION_ID);
            applicationSelected = legacy || Arrays.equals(aid, APPLICATION_ID);
            if (legacy) capabilityFile = LEGACY_CAPABILITY_FILE;
            return status(applicationSelected ? OK : 0x6a82);
        }
        if (command[2] != 0 || length != 2) return status(0x6a86);
        if (!applicationSelected) return status(0x6985);
        int fileId = unsignedShort(command, 5);
        selectedFile = switch (fileId) {
            case CAPABILITY_FILE_ID -> capabilityFile;
            case NDEF_FILE_ID -> messageFile;
            default -> null;
        };
        return status(selectedFile != null ? OK : 0x6a82);
    }

    private byte[] read(byte[] command) {
        if (command.length != 5) return status(0x6700);
        if (selectedFile == null) return status(0x6986);
        int offset = unsignedShort(command, 2);
        int length = command[4] == 0 ? 256 : command[4] & 0xff;
        if (offset >= selectedFile.length) return status(0x6b00);
        int available = Math.min(length, selectedFile.length - offset);
        byte[] response = new byte[available + 2];
        System.arraycopy(selectedFile, offset, response, 0, available);
        int status = available == length ? OK : 0x6282;
        response[available] = (byte) (status >> 8);
        response[available + 1] = (byte) status;
        int messageStart = Math.max(2, offset);
        int messageLimit = Math.min(offset + length, messageEnd);
        if (status == OK && selectedFile == messageFile && !reported && messageStart < messageLimit) {
            readBytes.set(messageStart, messageLimit);
            if (readBytes.nextClearBit(2) >= messageEnd) {
                reported = true;
                onLinkRead.run();
            }
        }
        return response;
    }

    private static int unsignedShort(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xff) << 8) | (bytes[offset + 1] & 0xff);
    }

    private static byte[] aidBytes(String aid) {
        byte[] bytes = new byte[aid.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(aid.substring(i * 2, i * 2 + 2), 16);
        }
        return bytes;
    }

    static byte[] status(int value) { return new byte[]{(byte) (value >> 8), (byte) value}; }
}
