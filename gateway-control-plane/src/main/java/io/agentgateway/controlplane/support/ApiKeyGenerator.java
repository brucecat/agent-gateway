package io.agentgateway.controlplane.support;

import java.security.SecureRandom;

public final class ApiKeyGenerator {

    private static final char[] ALPHABET =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private ApiKeyGenerator() {
    }

    public static KeyMaterial generate() {
        String accessKey = "ak_" + random(32);
        String secretKey = "sk_" + random(48);
        return new KeyMaterial(accessKey, secretKey, accessKey.substring(0, Math.min(10, accessKey.length())));
    }

    private static String random(int length) {
        char[] chars = new char[length];
        for (int i = 0; i < length; i++) {
            chars[i] = ALPHABET[RANDOM.nextInt(ALPHABET.length)];
        }
        return new String(chars);
    }

    public record KeyMaterial(String accessKey, String secretKey, String keyPrefix) {
    }
}
