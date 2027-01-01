package app.photoshare;

/**
 * Eight-band HSL and four-way color grading, baked into one 33³ lookup table.
 *
 * <p>Algorithm adapted from ProofTray's display adjustments (Apache License 2.0):
 * cylindrical HSL over encoded sRGB, luma-weighted grading wheels whose shadow / midtone /
 * highlight masks form a partition of unity, and a chroma-preserving luma mapping.
 * Preview and export share this table so graded pixels stay identical on both paths.
 */
final class Grade {
    static final int SIZE = 33;
    private static final float[] CENTERS = {0, 30, 60, 120, 180, 240, 270, 300};

    private Grade() {}

    /** True when any band or wheel would change pixels; blend and balance alone do nothing. */
    static boolean active(Recipe p) {
        for (int value : p.hsl) if (value != 0) return true;
        for (int i = 0; i < Recipe.GRADE_WHEELS; i++)
            if (p.grade[i * 3 + 1] != 0 || p.grade[i * 3 + 2] != 0) return true;
        return false;
    }

    /** Bakes the active adjustments, or returns null when they are the identity. */
    static Table bake(Recipe p) {
        if (!active(p)) return null;
        float[] hsl = new float[Recipe.HSL_BANDS * 3];
        boolean hslOn = false;
        for (int i = 0; i < hsl.length; i++) {
            hsl[i] = p.hsl[i] / 100f;
            if (hsl[i] != 0) hslOn = true;
        }
        float[][] wheelChroma = new float[Recipe.GRADE_WHEELS][3];
        float[] wheelSat = new float[Recipe.GRADE_WHEELS], wheelLum = new float[Recipe.GRADE_WHEELS];
        boolean gradeOn = false;
        for (int i = 0; i < Recipe.GRADE_WHEELS; i++) {
            int hue = p.grade[i * 3], sat = p.grade[i * 3 + 1], lum = p.grade[i * 3 + 2];
            if (sat != 0 || lum != 0) gradeOn = true;
            float[] color = fromHsl(hue, 1f, .5f);
            float y = luma(color[0], color[1], color[2]);
            for (int c = 0; c < 3; c++) wheelChroma[i][c] = color[c] - y;
            wheelSat[i] = sat / 100f;
            wheelLum[i] = lum / 100f;
        }
        float blend = p.blend / 100f, balance = p.balance / 100f;
        float[][] weightTable = null;
        if (gradeOn) {
            weightTable = new float[1025][];
            for (int i = 0; i <= 1024; i++) weightTable[i] = weights(i / 1024f, blend, balance);
        }
        final float step = 1f / (SIZE - 1);
        float[] values = new float[SIZE * SIZE * SIZE * 3];
        float[] rgb = new float[3];
        int at = 0;
        for (int b = 0; b < SIZE; b++) {
            for (int g = 0; g < SIZE; g++) {
                for (int r = 0; r < SIZE; r++) {
                    rgb[0] = r * step;
                    rgb[1] = g * step;
                    rgb[2] = b * step;
                    if (hslOn) applyHsl(rgb, hsl);
                    if (gradeOn) applyGrading(rgb, wheelChroma, wheelSat, wheelLum, weightTable);
                    values[at++] = clamp01(rgb[0]);
                    values[at++] = clamp01(rgb[1]);
                    values[at++] = clamp01(rgb[2]);
                }
            }
        }
        return new Table(values);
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
        float[] out = fromHsl(hue, saturation, light);
        rgb[0] = out[0];
        rgb[1] = out[1];
        rgb[2] = out[2];
    }

    private static void applyGrading(float[] rgb, float[][] wheelChroma, float[] wheelSat,
                                     float[] wheelLum, float[][] weightTable) {
        float luminance = clamp01(luma(rgb[0], rgb[1], rgb[2]));
        float[] toneWeights = weightTable[Math.round(luminance * 1024f)];
        float envelope = 4 * luminance * (1 - luminance);
        float sr = 0, sg = 0, sb = 0, lightShift = 0;
        for (int i = 0; i < Recipe.GRADE_WHEELS; i++) {
            float weight = i == 3 ? 1f : toneWeights[i];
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
        float position = clamp01(luma + balance * .25f);
        float halfWidth = .04f + .26f * blending * blending;
        float shadows = 1 - smooth(1f / 3 - halfWidth, 1f / 3 + halfWidth, position);
        float highlights = smooth(2f / 3 - halfWidth, 2f / 3 + halfWidth, position);
        float midtones = Math.max(0f, 1 - shadows - highlights);
        float total = shadows + midtones + highlights;
        return new float[]{shadows / total, midtones / total, highlights / total};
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

    private static float[] fromHsl(float hue, float saturation, float light) {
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
        return new float[]{r + lift, g + lift, b + lift};
    }

    /** A baked table with tetrahedral sampling, indexed by 8-bit sRGB channels. */
    static final class Table {
        private final float[] values;
        private final int[] ro = new int[256], go = new int[256], bo = new int[256];
        private final float[] rf = new float[256], gf = new float[256], bf = new float[256];

        Table(float[] values) {
            this.values = values;
            int stepR = 3, stepG = SIZE * 3, stepB = SIZE * SIZE * 3;
            for (int i = 0; i < 256; i++) {
                float position = i / 255f * (SIZE - 1);
                int cell = Math.min(SIZE - 2, (int) position);
                float fraction = position - cell;
                ro[i] = cell * stepR; rf[i] = fraction;
                go[i] = cell * stepG; gf[i] = fraction;
                bo[i] = cell * stepB; bf[i] = fraction;
            }
        }

        /** Maps one 8-bit sRGB pixel to a packed 0xRRGGBB value. */
        int map(int r, int g, int b) {
            float fr = rf[r], fg = gf[g], fb = bf[b];
            // Order the three axes by descending fraction: the simplex path visits four vertices.
            int s0, s1, s2;
            float f0, f1, f2;
            if (fr >= fg) {
                if (fg >= fb) { s0 = 3; s1 = SIZE * 3; s2 = SIZE * SIZE * 3; f0 = fr; f1 = fg; f2 = fb; }
                else if (fr >= fb) { s0 = 3; s1 = SIZE * SIZE * 3; s2 = SIZE * 3; f0 = fr; f1 = fb; f2 = fg; }
                else { s0 = SIZE * SIZE * 3; s1 = 3; s2 = SIZE * 3; f0 = fb; f1 = fr; f2 = fg; }
            } else {
                if (fr >= fb) { s0 = SIZE * 3; s1 = 3; s2 = SIZE * SIZE * 3; f0 = fg; f1 = fr; f2 = fb; }
                else if (fg >= fb) { s0 = SIZE * 3; s1 = SIZE * SIZE * 3; s2 = 3; f0 = fg; f1 = fb; f2 = fr; }
                else { s0 = SIZE * SIZE * 3; s1 = SIZE * 3; s2 = 3; f0 = fb; f1 = fg; f2 = fr; }
            }
            int a = ro[r] + go[g] + bo[b];
            int v1 = a + s0, v2 = v1 + s1, v3 = v2 + s2;
            float w0 = 1 - f0, w1 = f0 - f1, w2 = f1 - f2, w3 = f2;
            float[] v = values;
            int r8 = packed(v[a] * w0 + v[v1] * w1 + v[v2] * w2 + v[v3] * w3);
            int g8 = packed(v[a + 1] * w0 + v[v1 + 1] * w1 + v[v2 + 1] * w2 + v[v3 + 1] * w3);
            int b8 = packed(v[a + 2] * w0 + v[v1 + 2] * w1 + v[v2 + 2] * w2 + v[v3 + 2] * w3);
            return r8 << 16 | g8 << 8 | b8;
        }

        private static int packed(float channel) {
            int value = Math.round(channel * 255f);
            return value < 0 ? 0 : Math.min(255, value);
        }
    }
}
