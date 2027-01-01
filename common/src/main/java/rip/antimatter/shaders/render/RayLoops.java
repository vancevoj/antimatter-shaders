package rip.antimatter.shaders.render;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/** Only shorten verified ray loops. Leave all other programs alone. */
final class RayLoops {
    private RayLoops() {}

    // Match just the depth function and transform sequence, including conditional
    // branches. A new calculation in either region requires a fresh review.
    private static final String DEPTH = "50d8ac6d78acb1299961dd8cfc0a78f62eae788f4fa43ad44c4ca3855dee75ab";
    private static final String STEPS = "c671b4dc16f0b97dcc21bdbca5fd36a7d542c41b8b11d07b6123ec2b746d026c";
    private static final Pattern ALIAS = Pattern.compile(
            "#\\h*define\\h+(?:GetDistX|near|far|texCoord|currentDist|gbufferProjectionInverse"
            + "|gbufferModelViewInverse|shadowModelView|shadowProjection|viewPos|wpos|playerPos)\\b");

    private static final String CLOUD = "59aa3893f57110899e38fd44e1e4ad6678da8dd8c0a13d0f8cf39d4d12454db4";
    private static final String ACTIVE_CLOUD = "e3343767988c2a11b7b23573898c726df914e4f48ab197b7df4f4ed0bed7f62c";
    private static final Pattern HIT_ALIAS = Pattern.compile(
            "#\\h*(?:define|undef)\\h+(?:tracePosM|lTracePosXZ|lightMult|cloudMult|cloudShading|GetCloudNoise)\\b");
    private static final Pattern CLOUD_ALIAS = Pattern.compile(
            "#\\h*define\\h+(?:traceAdd|tracePos|cameraPos|nPlayerPos|minPlaneDistance|planeDistanceDif"
            + "|stepMult|sampleCount|dither|skyFade|lTracePos|lViewPosM|length|cloudPlayerPos)\\b");

    // Both the complete function and its enabled branches must agree.
    private static final String LIGHT = "ceeae546bc7e8d667b9efe7a1f9b1e8f40a4e861a59f0782572fe223ccfa19c9";
    private static final String ACTIVE_LIGHT = "0e1be7dd8663d1539fd04bbf5ac4ca3dad9347006b6ed832007136b33ff58d41";
    private static final Pattern REDEFINED = Pattern.compile(
            "#\\h*(?:define|undef)\\h+(?:distMult|dither|sampleCount|addition|noonFactor|shadowtex0|shadowMapBias"
            + "|isEyeInWater|vlSceneIntensity|rainFactor|DistortShadow|eyeBrightness|frameCounter|maxDist|amS\\w+)\\b");

    static String transform(String source, List<String> active) {
        return transform(source, active, false);
    }

    static String transform(String source, List<String> active, boolean groupVote) {
        String skip = "if (skyFade < 0.7) continue;";
        if (source.contains(skip) && active.stream().anyMatch(line -> line.contains(skip))) {
            String s = source.replace("\r", "");
            int start = s.indexOf("vec4 GetVolumetricClouds(");
            int branch = s.indexOf(skip, start);
            String exit = "return volumetricClouds;";
            int end = s.indexOf(exit, start);
            if (start >= 0 && branch > start && end > branch && !CLOUD_ALIAS.matcher(s).find()
                    && matches(s, start, end + exit.length(), CLOUD)) {
                // The first sample is on the outward ray for nonnegative jitter.
                // All three coordinates move away from the eye. Once a sample
                // is hidden by opaque depth, no later sample can be closer.
                String shorter = s.substring(0, branch) + "if (skyFade < 0.7) { if (dither >= 0.0) break; continue; }"
                        + s.substring(branch + skip.length());
                return shadeCloudHit(shorter, active, start);
            }
        }
        return light(source, active, groupVote);
    }

    // Search in lockstep until each pixel has either missed or accepted a
    // sample. Shade once after the loop so lanes reaching clouds at different
    // steps can run the same lighting instructions together.
    private static String shadeCloudHit(String s, List<String> active, int start) {
        if (s.contains("amHitCloud") || HIT_ALIAS.matcher(s).find()) return s;
        String live = String.join("\n", active);
        String exit = "return volumetricClouds;";
        int at = live.indexOf("vec4 GetVolumetricClouds(");
        int end = live.indexOf(exit, at);
        if (at < 0 || end <= at || !matches(live, at, end + exit.length(), ACTIVE_CLOUD)) return s;

        // Both the original function and its active branches have matched.
        // Keep the shadow rejection and its continue inside the search.
        int loop = s.indexOf("for (int i = 0; i < sampleCount; i++) {", start);
        int shade = s.indexOf("float cloudShading =", loop);
        int done = s.indexOf("break;", shade);
        int ret = s.indexOf(exit, start);
        if (loop <= start || shade <= loop || done <= shade || ret <= done) return s;
        String search = s.substring(loop, shade)
                .replace("float lTracePos =", "lTracePos =")
                .replace("float lTracePosXZ =", "lTracePosXZ =")
                .replace("float lightMult =", "lightMult =")
                .replace("float cloudMult =", "cloudMult =")
                .replace("vec3 tracePosM;", "");
        return s.substring(0, loop) + """
                bool amHitCloud = false;
                vec3 tracePosM;
                float lTracePos, lTracePosXZ, cloudMult, lightMult;
                """ + search + """
                        amHitCloud = true;
                        break;
                    }
                }
                if (amHitCloud) {
                """ + s.substring(shade, done) + "}\n" + s.substring(ret);
    }

    private static String light(String source, List<String> active, boolean groupVote) {
        if (!source.contains("vec4 GetVolumetricLight(") || source.contains("amLightRay")
                || active.stream().noneMatch(l -> l.contains("wpos = shadowProjection"))) return source;
        String s = source.replace("\r", "");
        int depth = s.indexOf("float GetDistX(");
        int function = s.indexOf("vec4 GetVolumetricLight(");
        int view = s.indexOf("vec4 viewPos = gbufferProjectionInverse", function);
        int loop = s.lastIndexOf("for (", view);
        String divide = "wpos /= wpos.w;";
        int end = s.indexOf(divide, view);
        if (depth < 0 || depth >= function || loop < function || view <= loop || end < view
                || s.lastIndexOf("float GetDistX(") != depth || ALIAS.matcher(s).find()
                || !matches(s, depth, s.indexOf('}', depth) + 1, DEPTH)
                || !matches(s, loop, end + divide.length(), STEPS)) return source;
        int player = s.indexOf("vec3 playerPos =", view);
        int shadow = s.indexOf("wpos = shadowModelView", player);
        if (player < view || shadow < player || end < shadow) return source;

        // With distance d, clip z is A - 1 - near*A/d. Multiply the clip
        // vector by d. Both world and light coordinates are now linear in d.
        // Their original perspective divides cancel that common scale.
        String integrated = s.substring(0, loop) + """
                float amLightRayScale = 2.0 * far / (far - near);
                vec4 amLightRayD = gbufferModelViewInverse * (gbufferProjectionInverse *
                        vec4(texCoord * 2.0 - 1.0, amLightRayScale - 1.0, 1.0));
                vec4 amLightRayB = gbufferModelViewInverse *
                        (gbufferProjectionInverse[2] * (-near * amLightRayScale));
                vec4 amLightRaySD = shadowProjection * (shadowModelView * amLightRayD);
                vec4 amLightRaySB = shadowProjection * (shadowModelView * amLightRayB);
                """ + s.substring(loop, view) + "vec4 wpos = amLightRayD * currentDist + amLightRayB;\n"
                + s.substring(player, shadow) + "wpos = amLightRaySD * currentDist + amLightRaySB;\n"
                + s.substring(end);
        if (!groupVote || !lightShape(s, LIGHT) || !lightShape(String.join("\n", active), ACTIVE_LIGHT)
                || s.contains("amSun") || s.contains("GL_ARB_shader_group_vote") || REDEFINED.matcher(s).find()) {
            return integrated;
        }
        return sunlight(integrated);
    }

    private static boolean lightShape(String s, String expected) {
        int start = s.indexOf("vec4 GetVolumetricLight(");
        String end = "return volumetricLight;";
        int at = s.indexOf(end, start);
        return start >= 0 && at > start && matches(s, start, at + end.length(), expected);
    }

    // In open daylight, adjacent pixels probe different points in the original
    // march. Rotate assignments every frame. A single dark or uncertain sample
    // puts the entire group back on the original path. Thin shadows can still
    // fall between the probes, so only use this estimate with temporal AA.
    private static String sunlight(String s) {
        int loop = s.indexOf("for (int i = 0; i < sampleCount; i++)", s.indexOf("float amLightRayScale"));
        if (loop < 0) return s;
        return "#extension GL_ARB_shader_group_vote : require\n" + s.substring(0, loop) + """
                #ifdef TAA
                bool amSunClear = noonFactor > 0.84 && eyeBrightness.y >= 224 && isEyeInWater == 0
                        && vlSceneIntensity == 0.0 && rainFactor == 0.0 && sampleCount == 10 && distMult >= 4.0
                        && (translucentMult == vec3(1.0) || depth0 >= maxCurrentDist);
                if (amSunClear) {
                    int amSunPhase = (int(gl_FragCoord.x) + 2 * (int(gl_FragCoord.y) & 1) + frameCounter) & 3;
                    for (int amSunI = amSunPhase; amSunI < 10; amSunI += 4) {
                        float amSunD = (amSunI + dither) * distMult + addition;
                        if (amSunD > maxCurrentDist) break;
                        vec4 amSunShadow = amLightRaySD * amSunD + amLightRaySB;
                        amSunShadow /= amSunShadow.w;
                        float amSunBias = 1.0 - shadowMapBias + length(amSunShadow.xy) * shadowMapBias;
                        vec3 amSunPos = DistortShadow(amSunShadow, amSunBias).xyz;
                        if (length(amSunPos.xy * 2.0 - 1.0) < 1.0) {
                            ivec2 amSunTexel = ivec2(amSunPos.xy * shadowMapResolutionM);
                            float amSunDepth = texelFetch(shadowtex0, amSunTexel, 0).x;
                            amSunClear = amSunClear && (amSunDepth - amSunPos.z) * 65536.0 >= 5.0;
                        }
                    }
                }
                if (allInvocationsARB(amSunClear)) {
                    // Sum equally spaced distances up to the first solid surface.
                    // Only the first point can be within the five-block fade.
                    float amSunStart = addition + distMult * dither;
                    float amSunN = clamp(floor((maxCurrentDist - amSunStart) / distMult) + 1.0, 0.0, float(sampleCount));
                    float amSunEnergy = amSunN * (amSunStart + 0.5 * (amSunN - 1.0) * distMult);
                    amSunEnergy -= min(amSunN, 1.0) * amSunStart * (1.0 - smoothstep(0.0, 5.0, amSunStart));
                    volumetricLight = vec4(amSunEnergy * 3.0 / (maxDist * sampleCount));
                } else
                #endif
                """ + s.substring(loop);
    }

    static boolean matches(String source, int start, int end, String expected) {
        if (end <= start || end > source.length()) return false;
        try {
            byte[] data = source.substring(start, end).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)).equals(expected);
        } catch (NoSuchAlgorithmException ignored) {
            return false;
        }
    }
}
