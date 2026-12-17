package app.photoshare;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

final class Password {
    private static final int ITERATIONS = 210_000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

    private Password() {}

    static String token(int bytes) {
        byte[] value = new byte[bytes];
        RANDOM.nextBytes(value);
        return ENCODER.encodeToString(value);
    }

    static String hash(String password) {
        String salt = token(16);
        return salt + "." + ENCODER.encodeToString(derive(password, salt));
    }

    static boolean matches(String password, String stored) {
        int separator = stored.indexOf('.');
        byte[] expected = Base64.getUrlDecoder().decode(stored.substring(separator + 1));
        return MessageDigest.isEqual(expected, derive(password, stored.substring(0, separator)));
    }

    private static byte[] derive(String password, String salt) {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), Base64.getUrlDecoder().decode(salt),
                ITERATIONS, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("无法处理相册密码", failure);
        } finally {
            spec.clearPassword();
        }
    }
}
