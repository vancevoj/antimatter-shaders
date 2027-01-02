// Exposed ground is the same material on both sides of a chunk edge.
// Only a real stalk samples the plant atlas and writes depth for its cutout.
vec4 meadowAlbedo() {
    if (am_vBeyond < 0.5) return am_texel(am_vUv) * am_vColor;
    if (am_vBlockId != 3 && am_vBlockId != 4) return am_vColor;
    // In 1.7.10 plants share the mipped terrain pass and its half-alpha cut.
    float d = length(am_vPos);
    vec4 texel = texture(gtexture, am_vUv);
    float cut = 0.5 + smoothstep(220.0, 340.0, d);
    if (texel.a < cut) discard;
    return vec4(texel.rgb * am_vColor.rgb, 1.0);
}
