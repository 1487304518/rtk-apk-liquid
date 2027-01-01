package com.rtk.crawler;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class Crypto {
    private Crypto() {}

    static String md5Hex(String text) {
        return hex(digest("MD5", text.getBytes(StandardCharsets.UTF_8)));
    }

    static String sha256Hex(byte[] data) {
        return hex(digest("SHA-256", data));
    }

    static String md5Hex(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        return hex(md.digest());
    }

    static String md5Hex(byte[] data) {
        return hex(digest("MD5", data));
    }

    static String sha256Hex(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        return hex(md.digest());
    }

    static byte[] digest(String algo, byte[] data) {
        try {
            return MessageDigest.getInstance(algo).digest(data);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    static String hex(byte[] data) {
        char[] map = "0123456789abcdef".toCharArray();
        char[] out = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            int v = data[i] & 0xff;
            out[i * 2] = map[v >>> 4];
            out[i * 2 + 1] = map[v & 0x0f];
        }
        return new String(out);
    }

    static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        new SecureRandom().nextBytes(b);
        return hex(b);
    }

    /**
     * The server's "key" parameter: MD5(secret + "&" + sorted("k=v" list) joined
     * by "&"). Verified against the 2027-01-01 captures for loginVerify, up/detail,
     * userBaseInfo and countDownNumNew.
     */
    static String signKey(String... items) {
        String[] sorted = items.clone();
        java.util.Arrays.sort(sorted);
        StringBuilder sb = new StringBuilder(Cfg.AES_KEY);
        for (String item : sorted) sb.append('&').append(item);
        return md5Hex(sb.toString());
    }

    static String padBase64(String text) {
        StringBuilder sb = new StringBuilder(text.trim().replace('-', '+').replace('_', '/'));
        while (sb.length() % 4 != 0) sb.append('=');
        return sb.toString();
    }

    /** Decrypts {"data","iv"} with the App's AES/CBC/NoPadding + trim scheme. */
    static String decryptEnvelope(String dataB64, String ivB64) throws Exception {
        byte[] ct = Base64.getDecoder().decode(padBase64(dataB64));
        byte[] iv = Base64.getDecoder().decode(padBase64(
                ivB64 == null || ivB64.isEmpty() ? Cfg.AES_IV_B64 : ivB64));
        byte[] key = Cfg.AES_KEY.getBytes(StandardCharsets.UTF_8);
        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        byte[] pt = cipher.doFinal(ct);
        int end = pt.length;
        while (end > 0) {
            byte b = pt[end - 1];
            if (b == 0 || b == ' ' || b == '\n' || b == '\r' || b == '\t') end--;
            else break;
        }
        return new String(pt, 0, end, StandardCharsets.UTF_8);
    }

    /** Java escapes non-ASCII phone_model chars the way the App does. */
    static String unicodeLiteral(String text) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            sb.append(String.format("\\u%04x", (int) text.charAt(i)));
        }
        return sb.toString();
    }
}
