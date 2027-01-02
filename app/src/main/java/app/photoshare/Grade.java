package app.photoshare;

import java.util.Arrays;

/**
 * Eight-band HSL and four-way color grading, baked into one lookup table.
 *
 * <p>Algorithm adapted from ProofTray's display adjustments (Apache License 2.0):
 * cylindrical HSL over encoded sRGB, luma-weighted grading wheels whose shadow / midtone /
 * highlight masks form a partition of unity, and a chroma-preserving luma mapping.
 * Preview and export share the same baking and tetrahedral sampling.
 */
final class Grade {
    /** Table grid used for exports and settled previews. */
    static final int SIZE = 33;
    /** Coarser grid for the transient bitmap shown while a gesture is still moving. */
    static final int FAST_SIZE = 17;
    private static final float[] CENTERS = {0, 30, 60, 120, 180, 240, 270, 300};
    private static final int KEY_SIZE = Recipe.HSL_BANDS * 3 + Recipe.GRADE_WHEELS * 3 + 3;
    private static final Object CACHE_LOCK = new Object();
    private static int[] cachedKey;
    private static Table cachedTable;

    private Grade() {}

    /** True when any band or wheel would change pixels; blend and balance alone do nothing. */
    static boolean active(Recipe p) {
        for (int value : p.hsl) if (value != 0) return true;
        for (int i = 0; i < Recipe.GRADE_WHEELS; i++)
            if (p.grade[i * 3 + 1] != 0 || p.grade[i * 3 + 2] != 0) return true;
        return false;
    }

    /** Bakes the active adjustments at full precision, or null when they are the identity. */
    static Table bake(Recipe p) {
        return bake(p, SIZE);
    }

    /**
     * Bakes the active adjustments, or returns null when they are the identity.
     * The most recent table is reused for identical settings, so a fast preview and the
     * full-resolution render that follows it (or an export of the same look) share one bake.
     */
    static Table bake(Recipe p, int size) {
        if (!active(p)) return null;
        int[] key = new int[KEY_SIZE];
        System.arraycopy(p.hsl, 0, key, 0, Recipe.HSL_BANDS * 3);
        System.arraycopy(p.grade, 0, key, Recipe.HSL_BANDS * 3, Recipe.GRADE_WHEELS * 3);
        key[KEY_SIZE - 3] = p.blend;
        key[KEY_SIZE - 2] = p.balance;
        key[KEY_SIZE - 1] = size;
        synchronized (CACHE_LOCK) {
            if (cachedKey != null && Arrays.equals(key, cachedKey)) return cachedTable;
        }
        Table table = compile(p, size);
        synchronized (CACHE_LOCK) {
            cachedKey = key;
            cachedTable = table;
        }
        return table;
    }

    private static Table compile(Recipe p, int size) {
        float[] hsl = new float[Recipe.HSL_BANDS * 3];
        boolean hslOn = false;
        for (int i = 0; i < hsl.length; i++) {
            hsl[i] = p.hsl[i] / 100f;
            if (hsl[i] != 0) hslOn = true;
        }
        float[][] wheelChroma = new float[Recipe.GRADE_WHEELS][3];
        float[] wheelSat = new float[Recipe.GRADE_WHEELS], wheelLum = new float[Recipe.GRADE_WHEELS];
        float[] color = new float[3];
        boolean gradeOn = false;
        for (int i = 0; i < Recipe.GRADE_WHEELS; i++) {
            int hue = p.grade[i * 3], sat = p.grade[i * 3 + 1], lum = p.grade[i * 3 + 2];
            if (sat != 0 || lum != 0) gradeOn = true;
            fromHsl(hue, 1f, .5f, color);
            float y = luma(color[0], color[1], color[2]);
            for (int c = 0; c < 3; c++) wheelChroma[i][c] = color[c] - y;
            wheelSat[i] = sat / 100f;
            wheelLum[i] = lum / 100f;
        }
        float blend = p.blend / 100f, balance = p.balance / 100f;
        float[] weightTable = null;
        if (gradeOn) {
            weightTable = new float[1025 * 3];
            for (int i = 0; i <= 1024; i++) weights(i / 1024f, blend, balance, weightTable, i * 3);
        }
        final float step = 1f / (size - 1);
        int[] packed = new int[size * size * size];
        float[] rgb = new float[3];
        int at = 0;
        for (int b = 0; b < size; b++) {
            for (int g = 0; g < size; g++) {
                for (int r = 0; r < size; r++) {
                    rgb[0] = r * step;
                    rgb[1] = g * step;
                    rgb[2] = b * step;
                    if (hslOn) applyHsl(rgb, hsl);
                    if (gradeOn) applyGrading(rgb, wheelChroma, wheelSat, wheelLum, weightTable);
                    packed[at++] = byteValue(rgb[0]) << 16 | byteValue(rgb[1]) << 8 | byteValue(rgb[2]);
                }
            }
        }
        return new Table(packed, size);
    }

    private static int byteValue(float channel) {
        int value = Math.round(clamp01(channel) * 255f);
        return value < 0 ? 0 : Math.min(255, value);
    }

    private static void applyHsl(float[] rgb, float[] hsl) {
        float r = rgb[0], g = rgb[1], b = rgb[2];
        float high = Math.max(r, Math.max(g, b)), low = Math.min(r, Math.min(g, b));
        float delta = high - low, light = (high + low) * .5f, hue = 0, saturation = 0;
        if (delta > 1e-7f) {
            if (high == r) hue = (g - b) / delta;
            else if (high == g) hue = 2 + (b - r) / delta;
            else hue = 4 + (r - g) / delta;
            hue = ((hue * 60f) % 360f + 360f) % 360f;
            saturation = delta / Math.max(1e-7f, 1 - Math.abs(2 * light - 1));
        }
        if (saturation <= 1e-5f) return;
        int lower = 0;
        for (int i = 1; i < Recipe.HSL_BANDS; i++) if (hue >= CENTERS[i]) lower = i;
        int upper = (lower + 1) % Recipe.HSL_BANDS;
        float end = upper == 0 ? 360f : CENTERS[upper];
        float mix = smooth(CENTERS[lower], end, hue);
        float influence = smooth(0f, .15f, saturation);
        int band = lower * 3, next = upper * 3;
        hue += 30f * lerp(hsl[band], hsl[next], mix) * influence;
        saturation = clamp01(saturation * (1 + lerp(hsl[band + 1], hsl[next + 1], mix)));
        light = clamp01(light + .4f * lerp(hsl[band + 2], hsl[next + 2], mix) * influence * 4 * light * (1 - light));
        fromHsl(hue, saturation, light, rgb);
    }

    private static void applyGrading(float[] rgb, float[][] wheelChroma, float[] wheelSat,
                                     float[] wheelLum, float[] weightTable) {
        float luminance = clamp01(luma(rgb[0], rgb[1], rgb[2]));
        int tw = Math.round(luminance * 1024f) * 3;
        float envelope = 4 * luminance * (1 - luminance);
        float sr = 0, sg = 0, sb = 0, lightShift = 0;
        for (int i = 0; i < Recipe.GRADE_WHEELS; i++) {
            float weight = i == 3 ? 1f : weightTable[tw + i];
            float amount = .35f * wheelSat[i] * weight * envelope;
            sr += wheelChroma[i][0] * amount;
            sg += wheelChroma[i][1] * amount;
            sb += wheelChroma[i][2] * amount;
            lightShift += .2f * wheelLum[i] * weight * envelope;
        }
        rgb[0] = clamp01(rgb[0] + sr);
        rgb[1] = clamp01(rgb[1] + sg);
        rgb[2] = clamp01(rgb[2] + sb);
        mapLuma(rgb, luma(rgb[0], rgb[1], rgb[2]) + lightShift);
    }

    /** Shadow / midtone / highlight masks that always sum to one. */
    static float[] weights(float luma, float blending, float balance) {
        float[] out = new float[3];
        weights(luma, blending, balance, out, 0);
        return out;
    }

    private static void weights(float luma, float blending, float balance, float[] out, int offset) {
        float position = clamp01(luma + balance * .25f);
        float halfWidth = .04f + .26f * blending * blending;
        float shadows = 1 - smooth(1f / 3 - halfWidth, 1f / 3 + halfWidth, position);
        float highlights = smooth(2f / 3 - halfWidth, 2f / 3 + halfWidth, position);
        float midtones = Math.max(0f, 1 - shadows - highlights);
        float total = shadows + midtones + highlights;
        out[offset] = shadows / total;
        out[offset + 1] = midtones / total;
        out[offset + 2] = highlights / total;
    }

    static float luma(float r, float g, float b) {
        return .2126f * r + .7152f * g + .0722f * b;
    }

    private static void mapLuma(float[] rgb, float target) {
        float source = luma(rgb[0], rgb[1], rgb[2]);
        target = clamp01(target);
        for (int c = 0; c < 3; c++) {
            if (target > source) rgb[c] += (1 - rgb[c]) * (target - source) / Math.max(1e-7f, 1 - source);
            else rgb[c] *= target / Math.max(1e-7f, source);
        }
    }

    private static float smooth(float a, float b, float x) {
        float t = clamp01((x - a) / (b - a));
        return t * t * (3 - 2 * t);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float clamp01(float value) {
        return value < 0 ? 0 : value > 1 ? 1 : value;
    }

    private static void fromHsl(float hue, float saturation, float light, float[] out) {
        float h = (((hue + 720) % 360) + 360) % 360 / 60f;
        float s = clamp01(saturation), l = clamp01(light);
        float chroma = (1 - Math.abs(2 * l - 1)) * s;
        float x = chroma * (1 - Math.abs(h % 2 - 1));
        float r, g, b;
        if (h < 1) { r = chroma; g = x; b = 0; }
        else if (h < 2) { r = x; g = chroma; b = 0; }
        else if (h < 3) { r = 0; g = chroma; b = x; }
        else if (h < 4) { r = 0; g = x; b = chroma; }
        else if (h < 5) { r = x; g = 0; b = chroma; }
        else { r = chroma; g = 0; b = x; }
        float lift = l - chroma * .5f;
        out[0] = r + lift;
        out[1] = g + lift;
        out[2] = b + lift;
    }

    /** A baked table with integer tetrahedral sampling, indexed by 8-bit sRGB channels. */
    static final class Table {
        private static final int F_BITS = 9, F_MASK = (1 << F_BITS) - 1;
        private final int[] packed;
        private final int[] infoR = new int[256], infoG = new int[256], infoB = new int[256];
        private final int strideG, strideB;

        Table(int[] packed, int size) {
            this.packed = packed;
            strideG = size;
            strideB = size * size;
            for (int i = 0; i < 256; i++) {
                float position = i / 255f * (size - 1);
                int cell = Math.min(size - 2, (int) position);
                int fraction = Math.round((position - cell) * 256f);
                infoR[i] = (cell << F_BITS) | fraction;
                infoG[i] = ((cell * strideG) << F_BITS) | fraction;
                infoB[i] = ((cell * strideB) << F_BITS) | fraction;
            }
        }

        /** Maps one 8-bit sRGB pixel to a packed 0xRRGGBB value. */
        int map(int r, int g, int b) {
            int ri = infoR[r], gi = infoG[g], bi = infoB[b];
            int fr = ri & F_MASK, fg = gi & F_MASK, fb = bi & F_MASK;
            // Order the three axes by descending fraction: the simplex path visits four vertices.
            int s0, s1, s2, f0, f1, f2;
            if (fr >= fg) {
                if (fg >= fb) { s0 = 1; s1 = strideG; s2 = strideB; f0 = fr; f1 = fg; f2 = fb; }
                else if (fr >= fb) { s0 = 1; s1 = strideB; s2 = strideG; f0 = fr; f1 = fb; f2 = fg; }
                else { s0 = strideB; s1 = 1; s2 = strideG; f0 = fb; f1 = fr; f2 = fg; }
            } else {
                if (fr >= fb) { s0 = strideG; s1 = 1; s2 = strideB; f0 = fg; f1 = fr; f2 = fb; }
                else if (fg >= fb) { s0 = strideG; s1 = strideB; s2 = 1; f0 = fg; f1 = fb; f2 = fr; }
                else { s0 = strideB; s1 = strideG; s2 = 1; f0 = fb; f1 = fg; f2 = fr; }
            }
            int a = (ri >> F_BITS) + (gi >> F_BITS) + (bi >> F_BITS);
            int v0 = packed[a], v1 = packed[a + s0], v2 = packed[a + s0 + s1], v3 = packed[a + s0 + s1 + s2];
            // Q8 weights sum to 256; channel products fit an int.
            int w0 = 256 - f0, w1 = f0 - f1, w2 = f1 - f2, w3 = f2;
            int red = ((v0 >> 16) * w0 + (v1 >> 16) * w1 + (v2 >> 16) * w2 + (v3 >> 16) * w3 + 128) >> 8;
            int green = (((v0 >> 8) & 255) * w0 + ((v1 >> 8) & 255) * w1
                    + ((v2 >> 8) & 255) * w2 + ((v3 >> 8) & 255) * w3 + 128) >> 8;
            int blue = ((v0 & 255) * w0 + (v1 & 255) * w1 + (v2 & 255) * w2 + (v3 & 255) * w3 + 128) >> 8;
            return red << 16 | green << 8 | blue;
        }
    }
}
