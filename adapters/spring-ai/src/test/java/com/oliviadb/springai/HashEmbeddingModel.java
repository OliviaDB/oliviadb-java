// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.springai;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/** A local stand-in embedding model: hashed bag of words and 5-letter stems, 256 dimensions. */
public class HashEmbeddingModel implements EmbeddingModel {
    static float[] vec(String text) {
        float[] v = new float[256];
        for (String w : text.toLowerCase().split("\\W+")) {
            if (w.isEmpty()) {
                continue;
            }
            for (String f : w.length() > 5 ? List.of(w, w.substring(0, 5)) : List.of(w)) {
                try {
                    byte[] h = MessageDigest.getInstance("SHA-1").digest(f.getBytes(StandardCharsets.UTF_8));
                    v[((h[0] & 0xFF) << 8 | (h[1] & 0xFF)) % 256] += 1;
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        double n = 0;
        for (float x : v) {
            n += x * x;
        }
        n = Math.sqrt(n) == 0 ? 1 : Math.sqrt(n);
        for (int i = 0; i < v.length; i++) {
            v[i] /= (float) n;
        }
        return v;
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<Embedding> out = new ArrayList<>();
        int i = 0;
        for (String t : request.getInstructions()) {
            out.add(new Embedding(vec(t), i++));
        }
        return new EmbeddingResponse(out);
    }

    @Override
    public float[] embed(Document document) {
        return vec(document.getText());
    }
}
