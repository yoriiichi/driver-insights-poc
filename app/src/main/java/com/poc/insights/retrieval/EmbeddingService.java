package com.poc.insights.retrieval;

import java.util.Locale;

import org.springframework.stereotype.Service;

/**
 * POC embedding provider.
 *
 * Default mode is a deterministic hashed bag-of-words projection into 768 dims:
 * zero external calls, stable across app and tests, good enough to demo hybrid
 * retrieval on a tiny corpus (FTS carries exact terms; this carries overlap).
 *
 * Swap point for production: replace with Azure OpenAI text-embedding-3-large
 * behind this same interface. Marked deliberately — do NOT ship mock embeddings.
 */
@Service
public class EmbeddingService {

    public static final int DIM = 768;

    public float[] embed(String text) {
        float[] v = new float[DIM];
        for (String token : text.toLowerCase(Locale.ROOT).split("\\W+")) {
            if (token.isBlank()) continue;
            int h = token.hashCode();
            int idx = Math.floorMod(h, DIM);
            v[idx] += (h % 2 == 0) ? 1f : -1f;
            // crude bigram-ish spread so related tokens overlap on more dims
            int idx2 = Math.floorMod(h * 31 + 7, DIM);
            v[idx2] += 0.5f;
        }
        double norm = 0;
        for (float x : v) norm += x * x;
        norm = Math.sqrt(norm);
        if (norm > 0) for (int i = 0; i < DIM; i++) v[i] /= (float) norm;
        return v;
    }
}
