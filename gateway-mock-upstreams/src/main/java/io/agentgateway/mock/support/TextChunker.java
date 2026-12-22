package io.agentgateway.mock.support;

import java.util.ArrayList;
import java.util.List;

public final class TextChunker {

    private TextChunker() {
    }

    /**
     * Splits text into pieces without breaking surrogate pairs.
     */
    public static List<String> chunk(String text, int maxCodePoints) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        if (maxCodePoints < 1) {
            throw new IllegalArgumentException("maxCodePoints must be positive");
        }
        int[] codePoints = text.codePoints().toArray();
        List<String> chunks = new ArrayList<>();
        for (int start = 0; start < codePoints.length; start += maxCodePoints) {
            int length = Math.min(maxCodePoints, codePoints.length - start);
            chunks.add(new String(codePoints, start, length));
        }
        return chunks;
    }

    public static String truncate(String text, int maxCodePoints) {
        if (text == null || text.isEmpty() || maxCodePoints < 1) {
            return "";
        }
        int[] codePoints = text.codePoints().toArray();
        if (codePoints.length <= maxCodePoints) {
            return text;
        }
        return new String(codePoints, 0, maxCodePoints) + "...";
    }
}
