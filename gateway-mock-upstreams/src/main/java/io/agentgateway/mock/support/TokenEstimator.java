package io.agentgateway.mock.support;

import io.agentgateway.mock.api.dto.TokenUsage;

/**
 * Small deterministic token estimator. It is not tied to a real tokenizer:
 * CJK code points count as one token each and other non-whitespace characters
 * are grouped in fours. Empty text still costs one token.
 */
public final class TokenEstimator {

    private TokenEstimator() {
    }

    public static int estimate(String text) {
        if (text == null || text.isBlank()) {
            return 1;
        }
        int cjk = 0;
        int other = 0;
        int offset = 0;
        while (offset < text.length()) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (Character.isWhitespace(codePoint)) {
                continue;
            }
            if (isCjk(codePoint)) {
                cjk++;
            } else {
                other++;
            }
        }
        return Math.max(1, cjk + (int) Math.ceil(other / 4.0));
    }

    public static TokenUsage usage(String prompt, String completion) {
        int promptTokens = estimate(prompt);
        int completionTokens = estimate(completion);
        return new TokenUsage(promptTokens, completionTokens, promptTokens + completionTokens);
    }

    private static boolean isCjk(int codePoint) {
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        return script == Character.UnicodeScript.HAN
                || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA
                || script == Character.UnicodeScript.HANGUL;
    }
}
