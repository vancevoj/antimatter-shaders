package rip.antimatter.shaders.vk;

import rip.antimatter.shaders.pack.PackInfo;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Loops of well-known packs, written so that the graphics card has less to do for the same result. A place is only changed when
 * its text is exactly the one that was worked out here (spaces aside); every other pack and version keeps what it has.
 */
final class Shorter {
    /** The pack's noise as red, and as green the same noise 23 to the right and 29 down (of 128): what {@link #NOISE} looks up in pairs. */
    static final String PAIR = "shorterNoise";
    static final int RIGHT = 23, DOWN = 29, OF = 128;

    private Shorter() {
    }

    /** {@code pair}: {@link #PAIR} is there. */
    static String fragment(String s, boolean pair) {
        if (pair && s.contains("float Noise3D(")) s = swap(s, NOISE, NOISE_SHORT);
        if (s.contains("vec4 GetNetherStorm(")) s = swap(s, STORM, STORM_SHORT);
        if (s.contains("vec4 GetVolumetricLight(") && s.contains("sampleDistribution")) {
            String t = swap(s, LIGHT_STEP, LIGHT_STEP_SHORT);
            if (t != s) {
                String u = swap(t, LIGHT_WEIGHT, LIGHT_WEIGHT_SHORT), v = swap(u, LIGHT_FAR, LIGHT_FAR_SHORT);
                if (u != t && v != u) s = v;
            }
        }
        return s;
    }

    /** Whether the pack's noise can be looked up in pairs: a picture of 128 pixels or a multiple of it. */
    static boolean pairs(PackInfo.Texture t) {
        byte[] d = t.data;
        if (!t.name.equals("noisetex") || t.stage != null || t.raw || t.clamp || !t.blur || d == null || d.length < 24 || d[1] != 'P' || d[2] != 'N' || d[3] != 'G') return false;
        int w = size(d, 16), h = size(d, 20);
        return w > 0 && h > 0 && w % OF == 0 && h % OF == 0;
    }

    private static int size(byte[] d, int at) {
        return (d[at] & 255) << 24 | (d[at + 1] & 255) << 16 | (d[at + 2] & 255) << 8 | d[at + 3] & 255;
    }

    /** Replaces the one place that reads like {@code from}; none or several: the text itself. */
    static String swap(String s, String from, String to) {
        StringBuilder p = new StringBuilder();
        for (String w : from.trim().split("\\s+")) p.append(p.isEmpty() ? "" : "\\s+").append(Pattern.quote(w));
        Matcher m = Pattern.compile(p.toString()).matcher(s);
        if (!m.find()) return s;
        int a = m.start(), b = m.end();
        return m.find() ? s : s.substring(0, a) + to + s.substring(b);
    }

    // ---- Complementary: a third dimension for the noise out of two layers of the picture, a fixed step apart

    private static final String NOISE = """
            float Noise3D(vec3 p) {
                p.z = fract(p.z) * 128.0;
                float iz = floor(p.z);
                float fz = fract(p.z);
                vec2 a_off = vec2(23.0, 29.0) * (iz) / 128.0;
                vec2 b_off = vec2(23.0, 29.0) * (iz + 1.0) / 128.0;
                float a = texture2DLod(noisetex, p.xy + a_off, 0.0).r;
                float b = texture2DLod(noisetex, p.xy + b_off, 0.0).r;
                return mix(a, b, fz);
            }""", NOISE_SHORT = "uniform sampler2D " + PAIR + """
            ;
            float Noise3D(vec3 p) {
                p.z = fract(p.z) * 128.0;
                float iz = floor(p.z);
                float fz = fract(p.z);
                vec2 ab = texture2DLod(shorterNoise, p.xy + vec2(23.0, 29.0) * (iz) / 128.0, 0.0).rg;
                return mix(ab.x, ab.y, fz);
            }""";

    // ---- Complementary, Nether: nothing is added outside of the storm's height, and nothing after it is full

    private static final String STORM = """
                    vec3 wind = vec3(frameTimeCounter * 0.002);

                    vec3 tracePosM = tracePos * 0.001;
                    tracePosM.y += tracePosM.x;
                    tracePosM += Noise3D(tracePosM - wind) * 0.01;
                    tracePosM = tracePosM * vec3(2.0, 0.5, 2.0);

                    float traceAltitudeM = abs(tracePos.y - NETHER_STORM_LOWER_ALT);
                    if (tracePos.y < NETHER_STORM_LOWER_ALT) traceAltitudeM *= 10.0;
                    traceAltitudeM = 1.0 - min1(abs(traceAltitudeM) / NETHER_STORM_HEIGHT);

                    for (int h = 0; h < 4; h++) {
                        float stormSample = pow2(Noise3D(tracePosM + wind));
                        stormSample *= traceAltitudeM;
                        stormSample = pow2(pow2(stormSample));
                        stormSample *= sqrt1(max0(1.0 - lTracePos / maxDist));

                        netherStorm.a += stormSample;
                        tracePosM *= 2.0;
                        wind *= -2.0;
                    }
            """, STORM_SHORT = """
                    float traceAltitudeM = abs(tracePos.y - NETHER_STORM_LOWER_ALT);
                    if (tracePos.y < NETHER_STORM_LOWER_ALT) traceAltitudeM *= 10.0;
                    traceAltitudeM = 1.0 - min1(abs(traceAltitudeM) / NETHER_STORM_HEIGHT);

                    if (traceAltitudeM > 0.0) {
                        vec3 wind = vec3(frameTimeCounter * 0.002);

                        vec3 tracePosM = tracePos * 0.001;
                        tracePosM.y += tracePosM.x;
                        tracePosM += Noise3D(tracePosM - wind) * 0.01;
                        tracePosM = tracePosM * vec3(2.0, 0.5, 2.0);

                        float shorterStorm = 0.0;
                        for (int h = 0; h < 4; h++) {
                            shorterStorm += pow2(pow2(pow2(Noise3D(tracePosM + wind)) * traceAltitudeM));
                            tracePosM *= 2.0;
                            wind *= -2.0;
                        }
                        netherStorm.a += shorterStorm * sqrt1(max0(1.0 - lTracePos / maxDist));
                        if (netherStorm.a * NETHER_STORM_I > 1.001 && translucentMultM == vec3(1.0)) break;
                    }
            """;

    // ---- Complementary: light shafts. The distance and its weight come from the same logarithm, and a circle needs no root

    private static final String LIGHT_STEP = """
                        float t = (float(i) + dither) / float(nearSamples);
                        nextDistance = pow(t, sampleDistribution) * activeThreshold;
            """, LIGHT_STEP_SHORT = """
                        float t = (float(i) + dither) / float(nearSamples);
                        shorterLog = log2(max(t, 1e-9)) * sampleDistribution;
                        nextDistance = exp2(shorterLog) * activeThreshold;
                        shorterLog += shorterReach;
            """, LIGHT_FAR = """
                    float currentWeight = lastWeight;
                    float nextWeight    = smoothstep1(pow(nextDistance / maxDistance, fogCurve));
            """, LIGHT_FAR_SHORT = """
                    float currentWeight = lastWeight;
                    float nextWeight    = smoothstep1(i <= nearSamples ? exp2(shorterLog * fogCurve) : pow(nextDistance / maxDistance, fogCurve));
            """, LIGHT_WEIGHT = """
                float lastWeight = smoothstep1(pow(lastDistance / maxDistance, fogCurve));
            """, LIGHT_WEIGHT_SHORT = """
                float lastWeight = 0.0; // smoothstep1(pow(0.0, fogCurve))
                float shorterLog = 0.0, shorterReach = log2(activeThreshold / maxDistance);
            """;
}
