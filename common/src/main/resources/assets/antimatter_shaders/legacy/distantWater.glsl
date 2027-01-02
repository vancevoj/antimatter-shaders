// The distant terrain uses near=1 and its own far plane. Read the same
// two points on the view ray as finish.fsh, using that projection.
uniform sampler2D depthtex0, depthtex1;
uniform float amRiverRange;
uniform vec4 stillMean;

// The direct pass uses the biome multiplier alone. Distant vertices already
// contain the sprite colour, which would tint only the far half of a lake blue.
vec3 waterTint(AmSurface s) {
    if (s.beyond < 0.5) return s.tint.rgb;
    if (s.uv.y < 0.0) discard;
    if (stillMean.a <= 0.0) return vec3(1.0);
    return clamp(s.tint.rgb / max(stillMean.rgb, vec3(1.0 / 255.0)), 0.0, 1.0);
}

bool acrossShore() {
    if (amRiverRange <= 0.0) return false;
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    return texelFetch(depthtex1, pixel, 0).r >= 1.0 && texelFetch(depthtex0, pixel, 0).r < 1.0;
}
uniform vec4 am_farOrigin;
vec4 distantWater(AmSurface s, float exposure) {
    bool distant = s.beyond > 0.5;
    if (distant && s.uv.y < 0.0) discard;
    vec3 ray = unit(s.pos);
    float blocks = s.uv.x > 0.0 ? s.uv.x : 5.0;
    float column = min(64.0, (blocks - 1.0 / 9.0) / max(0.04, abs(ray.y)));
    float opaque = texelFetch(depthtex0, ivec2(gl_FragCoord.xy), 0).r;
    if ((!distant || opaque > gl_FragCoord.z) && opaque < 1.0) {
        float end = distant ? abs(am_farOrigin.w) * 1.5 + 512.0 : amRiverRange;
        float below = end / (end - opaque * (end - 1.0));
        column = min(64.0, max(0.0, s.dist * (below * gl_FragCoord.w - 1.0)));
    }
    vec2 slope = ripples(s.pos, s.dist);
    vec3 n = unit(vec3(slope.x, 1.0, slope.y));
    vec3 reflected = reflect(ray, n);
    float gloss = reflectance(n, ray);
    vec3 body = aquatic(column) * (0.395 + 0.605 * dayLight()) * exposure;
    if (s.light.x > 0.01)
        body += 0.5 * am_lampTint(s.pos, vec3(0.0,1.0,0.0), vec3(1.0,0.67,0.318)) * pow4(s.light.x);
    vec3 water = mix(body, air(reflected) * exposure, gloss) + waterGlint(reflected) * exposure;
    float path = min(s.dist, 100.0) + 0.28 * max(s.dist - 100.0, 0.0);
    float mist = max(smoothstep(0.625, 0.985, length(s.pos.xz) / max(am_cameraDelta.w,1.0)),
                     1.0 - exp2(-HAZE * path * 0.0031));
#ifdef CINEMA
    // It is murky: three blocks down the ground is gone.
    float murk = 1.0 - exp2(-column * (0.46 / WATER_CLARITY));
    float alpha = sat(0.10 + 0.88 * murk + 0.72 * gloss + mist);
#else
    float murk = 1.0 - exp2(-column * (0.27 / WATER_CLARITY));
    float alpha = sat(0.25 + 0.68 * murk + 0.58 * gloss + mist);
#endif
    // Include the faint surface tint and absorb light from the bed. The
    // removed light should not brighten the water itself.
    vec3 result = mix(water, skyLine(), mist) * alpha;
    vec3 transmission = vec3(1.0 - alpha);
#ifdef CINEMA
    transmission *= exp2(-min(column,40.0) * vec3(0.34,0.185,0.170));
#else
    transmission *= 0.85;
#endif
    result += transmission * (0.16 * s.albedo.rgb) * vec3(0.52,0.94,1.0);
    float coverage = 1.0 - 0.84 * transmission.g;
    return vec4(result / coverage, coverage);
}
