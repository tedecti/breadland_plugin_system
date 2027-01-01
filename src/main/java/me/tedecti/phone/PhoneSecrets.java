package me.tedecti.phone;

import java.util.Arrays;
import java.util.Base64;

/**
 * Messages of chats of two that are locked by the mod of the sender and opened by the mod of the receiver. The server keeps
 * them and the open keys, and cannot read anything: the secret keys never come here.
 *
 * <p>A message is 3, the open key of the sender, that of the receiver, 12 random bytes, then the locked number and text, and 16 bytes that
 * protect them. By the number the mods see messages that are repeated or moved. The other half is {@code me.tedecti.phone.chat} in the mod.</p>
 */
final class PhoneSecrets {
    static final int KEY = 32;
    /** What is there besides the text or the voice. */
    static final int AROUND = 1 + 2 * KEY + 12 + 8 + 16;
    /** With a number inside. Messages that begin with 1 have none: they are kept, but new ones are not taken. 2 is an open voice. */
    static final byte VERSION = 3;
    private static final int LEAST = AROUND;
    /** A screen has up to 300 messages, and all of it must fit into a megabyte. */
    static final int MOST = LEAST + 2100;

    private PhoneSecrets() {}

    /** @return null if this cannot be a message */
    static byte[] read(String input) {
        if (input == null || input.length() > (MOST + 2) / 3 * 4) return null;
        try {
            byte[] secret = Base64.getDecoder().decode(input);
            return secret.length > LEAST && secret.length <= MOST && secret[0] == VERSION ? secret : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Whether a file from the mod looks like something locked. */
    static boolean isLocked(byte[] file) {
        return file.length > LEAST && file[0] == VERSION;
    }

    /** Whether it is locked with the present keys of both: otherwise nobody could open it. */
    static boolean isFor(byte[] secret, byte[] sender, byte[] receiver) {
        return sender != null && receiver != null && Arrays.equals(secret, 1, 1 + KEY, sender, 0, KEY) && Arrays.equals(secret, 1 + KEY, 1 + 2 * KEY, receiver, 0, KEY);
    }
}
