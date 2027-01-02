// Exposed ground is the same material on both sides of a chunk edge.
// Only a real stalk samples the plant atlas and writes depth for its cutout.
vec4 meadowAlbedo() {
    if (am_vBeyond < 0.5) return am_texel(am_vUv) * am_vColor;
    if (am_vBlockId != 3 && am_vBlockId != 4) return am_vColor;
    // Minecraft draws these cutouts without mipmaps. Only start filtering
    // after they shrink to a few pixels, away from the real chunk edge.
    float d = length(am_vPos);
    vec4 texel = texture(gtexture, am_vUv, -12.0 * (1.0 - smoothstep(135.0, 240.0, d)));
    float cut = 0.34 - 0.16 * smoothstep(60.0, 160.0, d) + smoothstep(220.0, 340.0, d);
    if (texel.a < cut) discard;
    return vec4(texel.rgb * am_vColor.rgb, 1.0);
}
