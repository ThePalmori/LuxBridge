package ru.luxbridge;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

final class BackupCipher {
    static final int MAX_SIZE = 8192;
    private static final byte[] FORMAT = {'L', 'B', 'X', 1};
    private static final int SALT_SIZE = 16;
    private static final int NONCE_SIZE = 12;
    private static final int HEADER_SIZE = FORMAT.length + SALT_SIZE + NONCE_SIZE;
    private static final int TAG_SIZE = 16;
    private static final int ITERATIONS = 600_000;

    private BackupCipher() {}

    static byte[] seal(byte[] plain, char[] password) throws GeneralSecurityException {
        SecureRandom random = new SecureRandom();
        byte[] header = new byte[HEADER_SIZE];
        random.nextBytes(header);
        System.arraycopy(FORMAT, 0, header, 0, FORMAT.length);
        byte[] encrypted = transform(Cipher.ENCRYPT_MODE, header, plain, password);
        byte[] file = Arrays.copyOf(header, HEADER_SIZE + encrypted.length);
        System.arraycopy(encrypted, 0, file, HEADER_SIZE, encrypted.length);
        return file;
    }

    static byte[] open(byte[] file, char[] password) throws GeneralSecurityException, IOException {
        if (file.length < HEADER_SIZE + TAG_SIZE || file.length > MAX_SIZE
                || !Arrays.equals(FORMAT, Arrays.copyOf(file, FORMAT.length))) {
            throw new IOException("Неверный формат резервной копии LuxBridge");
        }
        return transform(Cipher.DECRYPT_MODE, Arrays.copyOf(file, HEADER_SIZE),
                Arrays.copyOfRange(file, HEADER_SIZE, file.length), password);
    }

    private static byte[] transform(int mode, byte[] header, byte[] input, char[] password)
            throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password, Arrays.copyOfRange(header, FORMAT.length, FORMAT.length + SALT_SIZE),
                ITERATIONS, 256);
        byte[] key = null;
        try {
            key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_SIZE * 8, header, FORMAT.length + SALT_SIZE, NONCE_SIZE));
            cipher.updateAAD(header);
            return cipher.doFinal(input);
        } finally {
            spec.clearPassword();
            if (key != null) Arrays.fill(key, (byte) 0);
        }
    }
}
