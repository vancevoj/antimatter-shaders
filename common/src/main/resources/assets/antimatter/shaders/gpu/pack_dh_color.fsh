#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D amLodColor;
uniform sampler2D amLodDepth;
uniform sampler2D amNearDepth;
uniform sampler2D amSkyDepth;
uniform sampler2D amSurfaceDepth;
layout(std140) uniform DhFrame {
    mat4 gbufferProjectionInverse;
    mat4 dhProjectionInverse;
    vec3 fogColor;
    float far;
    float rainStrength;
    float blindness;
    float darknessFactor;
    int isEyeInWater;
    vec3 shadowLightPosition;
    vec3 skyColor;
    int amDhClassicFog;
    vec3 upPosition;
    int dhRenderDistance;
    int amDhKeepFog;
};
layout(location = 0) in vec2 uv;
layout(location = 1) in vec4 packLight;
layout(location = 2) in vec3 viewRay;
layout(location = 0) out vec4 fragColor;

ivec2 pixel(vec2 at, ivec2 sz) {
    return clamp(ivec2(at * vec2(sz)), ivec2(0), sz - 1);
}

// Reconstruct each ray with its own clip planes, using block distances for
// matching surfaces. Numerical depth values from the two cameras cannot be
// compared directly. Reject singular rays instead of projecting through them.
float rayDistance(mat4 inv, vec2 at, float depth) {
    vec4 pos = inv * vec4(at * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
    return pos.w > 0.0000001 ? length(pos.xyz) / pos.w : -1.0;
}

// The near LOD fade is a screen-space stipple. A cross of four neighbors
// sees different coverage on alternate pixels of a checkerboard. An even
// four by four footprint integrates both phases of the fade. Keep sharp
// center colors where available. Only reconstruct gaps over opaque terrain.
float surfaceCoverage(ivec2 center, ivec2 size, float nearBlocks, float tolerance,
                      bool repair, out vec4 color) {
    vec4 sum = vec4(0.0);
    float total = 0.0;
    float count = 0.0;
    color = vec4(0.0);
    vec2 scale = 1.0 / vec2(size);
    for (int y = -1; y <= 2; ++y) {
        for (int x = -1; x <= 2; ++x) {
            ivec2 q = center + ivec2(x, y);
            if (any(lessThan(q, ivec2(0))) || any(greaterThanEqual(q, size))) continue;
            float z = texelFetch(amLodDepth, q, 0).r;
            if (!(z > 0.0 && z < 1.0)) continue;
            float other = rayDistance(dhProjectionInverse, (vec2(q) + vec2(0.5)) * scale, z);
            if (!(abs(other - nearBlocks) < tolerance)) continue;
            if (repair) {
                vec4 c = texelFetch(amLodColor, q, 0);
                if (all(equal(c, vec4(0.0)))) continue;
                if (c.a == 0.0) c.a = 1.0;
                // Preserve geometric coverage, but give color from the closest matching
                // surface more weight than a diagonal sample several texels away.
                float offset = (other - nearBlocks) / tolerance;
                float influence = 1.0 / (float(x * x + y * y) + 1.0 + 4.0 * offset * offset);
                sum += c * influence;
                total += influence;
            }
            count += 1.0;
        }
        // Coverage reaches full opacity at 12. With a valid center we need no more samples.
        if (!repair && count >= 12.0) return count;
    }
    if (total > 0.0) color = sum / total;
    return count;
}

// Estimate the visible face from the DH depth plane. Do not shade across
// broken stipple, silhouettes or a missing center reconstructed from neighbors.
vec3 lodPoint(ivec2 p, ivec2 size, float depth) {
    vec2 xy = (vec2(p) + 0.5) * (2.0 / vec2(size)) - 1.0;
    vec4 pos = dhProjectionInverse * vec4(xy, 2.0 * depth - 1.0, 1.0);
    return pos.xyz / max(0.0000001, pos.w);
}

float relief(ivec2 p, ivec2 size, float z) {
    if (any(greaterThanEqual(p + 1, size))) return 0.0;
    ivec2 right = p + ivec2(1, 0);
    ivec2 above = p + ivec2(0, 1);
    float zx = texelFetch(amLodDepth, right, 0).r;
    float zy = texelFetch(amLodDepth, above, 0).r;
    if (!(min(zx, zy) > 0.0 && max(zx, zy) < 1.0)) return 0.0;
    vec3 a = lodPoint(p, size, z);
    vec3 dx = lodPoint(right, size, zx) - a;
    vec3 dy = lodPoint(above, size, zy) - a;
    float stepLimit = max(0.5, abs(a.z) * 0.015);
    if (max(abs(dx.z), abs(dy.z)) > stepLimit) return 0.0;
    vec3 n = cross(dx, dy);
    vec3 light = shadowLightPosition / max(0.001, length(shadowLightPosition));
    return clamp(dot(n, light) / max(0.000001, length(n)), -1.0, 1.0);
}

void main() {
    vec2 at = uv;
#ifdef AM_LOD_COVERAGE
    // The inset is diagnostic only. Keep every channel below the pure magenta marker.
    vec2 small = (uv - vec2(0.025, 0.70)) * 4.0;
    bool inset = all(greaterThanEqual(small, vec2(0.0))) && all(lessThan(small, vec2(1.0)));
    if (inset) at = small;
#endif
    // The opaque and sky snapshots share the same depth format and projection.
    // An exact match detects unchanged background even with a finite sky depth.
    float skyZ = texelFetch(amSkyDepth, pixel(at, textureSize(amSkyDepth, 0)), 0).r;
    float nearZ = texelFetch(amNearDepth, pixel(at, textureSize(amNearDepth, 0)), 0).r;
    ivec2 size = textureSize(amLodDepth, 0);
    ivec2 center = pixel(at, size);
    // Opaque depth can describe a lake bed many blocks behind the visible water.
    // Only a closer depth can replace it. A clear or later invalid depth cannot uncover land.
    float surfaceZ = texelFetch(amSurfaceDepth, pixel(at, textureSize(amSurfaceDepth, 0)), 0).r;
    bool transparentFront = surfaceZ > 0.0 && surfaceZ < nearZ;
    if (transparentFront) nearZ = surfaceZ;
    bool sky = nearZ == skyZ || nearZ == 1.0;
#ifdef AM_LOD_COVERAGE
    if (inset) {
        float d = texelFetch(amLodDepth, center, 0).r;
        bool land = d > 0.0 && d < 1.0;
        vec4 layer = texelFetch(amLodColor, center, 0);
        fragColor = vec4(land ? 0.8 : 0.04, layer.a > 0.0 ? 0.8 : 0.04, sky ? 0.8 : 0.04, 1.0);
        return;
    }
#endif
    if (isEyeInWater != 0 || blindness > 0.0 || darknessFactor > 0.0) discard;
    bool classicFog = amDhClassicFog != 0;
    float rangeBlocks = max(32.0, far);
    vec3 direction = normalize(viewRay);
    vec3 up = upPosition * 0.01;
    float vertical = dot(direction, up);
    float horizontal = sqrt(max(0.0, 1.0 - vertical * vertical));
    float weight = 1.0;
    float nearBlocks = 0.0;
    float distanceRatio = 0.0;
    if (!sky) {
        if (nearZ <= 0.5625) discard;
        nearBlocks = rayDistance(gbufferProjectionInverse, at, nearZ);
        // Keep local shading until the coarse layer is dense. Water and glass
        // need more of the pack's refraction and reflections than opaque land.
        // Chunk coverage is horizontal. Height above a lake should not
        // make the water underneath the player turn into distant terrain.
        distanceRatio = nearBlocks * (classicFog ? 1.0 : horizontal) / rangeBlocks;
        vec2 band = transparentFront ? (classicFog ? vec2(0.82, 1.02) : vec2(0.83, 1.0))
                                     : (classicFog ? vec2(0.62, 0.95) : vec2(0.71, 0.99));
        weight = smoothstep(band.x, band.y, distanceRatio);
        if (!(weight > 0.0)) discard;
    }

    // Fetch DH only after cheap foreground and eye checks. A clean sky ray needs no color.
    float d = texelFetch(amLodDepth, center, 0).r;
    bool land = d > 0.0 && d < 1.0;
    if (sky && !land) discard;
    vec4 layer = texelFetch(amLodColor, center, 0);
    float lodBlocks = land ? rayDistance(dhProjectionInverse, at, d) : -1.0;
    bool valid = lodBlocks > 0.0 && any(notEqual(layer, vec4(0.0)));
    bool original = valid;
    if (valid && layer.a == 0.0) layer.a = 1.0;
    if (sky) {
        if (!valid) discard;
    } else {
        float tolerance = max(4.0, nearBlocks * 0.075);
        float delta = abs(lodBlocks - nearBlocks);
        float match = valid ? 1.0 - smoothstep(tolerance, 2.0 * tolerance, delta) : 0.0;
        vec2 ramp = classicFog ? vec2(0.96, 1.16) : vec2(0.89, 1.0);
        float fade = 1.0 - smoothstep(ramp.x, ramp.y, distanceRatio);
        if (match < 1.0 || fade > 0.0) {
            vec4 recovered;
            float samples = surfaceCoverage(center, size, nearBlocks, tolerance, match < 1.0, recovered);
            if (match < 1.0) {
                if (samples >= 2.0) {
                    original = false;
                    layer = mix(recovered, layer, match);
                    lodBlocks = mix(nearBlocks, lodBlocks, match);
                } else {
                    weight *= match;
                }
            }
            weight *= mix(1.0, smoothstep(0.0, 12.0, samples), fade);
            if (!(weight > 0.0)) discard;
        }
    }
#ifdef AM_LOD_COVERAGE
    fragColor = vec4(1.0, 0.0, 1.0, 1.0);
#else
    // The DH layer arrives after the pack's final color pass. Use the
    // finished horizon for both the incident light and the air between
    // the camera and the surface. Never add a second fog to pack pixels.
    vec3 fog = clamp(fogColor, 0.0, 1.0);
    float ratio = lodBlocks / rangeBlocks;
    vec3 base = clamp(layer.rgb, 0.0, 1.0);
    vec3 air = fog;
    vec3 lit;
    float glow = 0.0;
    float forward = 0.0;
    if (packLight.a < 0.0) {
        lit = mix(base, sqrt(base), 0.58 * max(fog.r, max(fog.g, fog.b)));
    } else {
        vec3 skyTint = mix(clamp(skyColor, 0.0, 1.0), packLight.rgb, packLight.a);
        air = mix(fog, skyTint, 0.44);
        float daylight = max(air.r, max(air.g, air.b));
        lit = mix(base, sqrt(base), 0.43 * daylight);
        vec3 tint = skyTint - vec3(dot(skyTint, vec3(0.2126, 0.7152, 0.0722)));
        float sun = original ? relief(center, size, d) : 0.0;
        if (!classicFog) {
            // Saturated light near the horizon can illuminate the entire
            // landscape. Keep weak samples, overcast skies and night neutral.
            vec3 light = shadowLightPosition * 0.01;
            float low = 1.0 - smoothstep(0.08, 0.48, abs(dot(light, up)));
            float peak = max(packLight.r, max(packLight.g, packLight.b));
            glow = low * packLight.a * smoothstep(0.30, 0.85, peak)
                 * smoothstep(0.04, 0.20, length(tint)) * (1.0 - rainStrength);
            forward = glow * smoothstep(0.0, 0.95, dot(direction, light));
            vec3 horizon = packLight.rgb * max(vec3(0.55), 1.0 + 1.4 * glow * (packLight.rgb - peak));
            air = mix(air, horizon, 0.84 * packLight.a);
            lit *= 1.0 + glow * (0.12 + clamp(2.35 * tint, -0.48, 0.52));
        }
        lit *= 1.0 + 0.19 * tint + (0.085 + 0.10 * glow) * sun * (1.0 - rainStrength);
        lit += 0.055 * skyTint * (1.0 - daylight) * smoothstep(0.64, 1.1, ratio);
    }
    float haze = 0.0;
    if (classicFog) {
        haze = 1.0 - exp2(-0.48 * (1.0 + rainStrength) * max(0.0, ratio - 0.83));
    } else if (amDhKeepFog == 0) {
        // Extinction starts inside the overlap, in actual blocks. Changing
        // a 256 chunk DH radius must not clear the haze from a nearby lake.
        // The slower second term still spans the full configured distance.
        float travel = max(0.0, lodBlocks - 32.0);
        float local = travel / (480.0 + travel);
        float span = float(dhRenderDistance) - rangeBlocks;
        if (span <= 0.0) span = 5.0 * rangeBlocks;
        float t = clamp((lodBlocks * horizontal - rangeBlocks) / span, 0.0, 1.0);
        float density = local * (0.95 + 0.82 * glow + 0.86 * forward) + t * (0.60 + 1.35 * t);
        haze = 1.0 - exp2(-density * (1.0 + 1.35 * rainStrength));
        // Fade only into unobstructed, already graded pack sky.
        if (sky) weight *= 1.0 - smoothstep(0.68, 1.0, t);
    }
    fragColor = vec4(mix(clamp(lit, 0.0, 1.0), air, haze), weight * layer.a);
#endif
}
