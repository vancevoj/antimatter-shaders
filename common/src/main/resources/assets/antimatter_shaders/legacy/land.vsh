#version 330 compatibility
// The old terrain renderer supplies position, tint and atlas coordinates through fixed-function arrays.
uniform mat4 gbufferModelViewInverse;
uniform vec4 waterStill, waterFlow;
uniform sampler2D nativeMaterials;
uniform int nativeMaterialActive;
uniform vec4 am_farOrigin;
// A real chunk far away: its place from the eye, and how far the land goes. 0: one of the game's own.
uniform vec4 am_realOrigin, stillMean;
out vec4 am_vColor, am_vLight;
out vec2 am_vUv, am_vLm;
out vec3 am_vPos;
flat out int am_vBlockId;
out float am_vEmission;
flat out float am_vBeyond;
uniform vec4 am_plant[24];
vec2 sprout(inout vec3 pos, int sprite) {
    float packedSide = floor(gl_MultiTexCoord0.w / 256.0);
    float corner = mod(packedSide, 4.0);
    float right = step(2.0, corner);
    float bottom = step(1.0, abs(corner - 1.5));
    float shift = mod(floor(gl_MultiTexCoord0.x / 256.0), 256.0);
    vec2 offsetXZ = vec2(floor(packedSide / 8.0), floor(shift / 16.0)) / 15.0 - 0.5;
    if (sprite < 2) pos.y += (mod(shift, 16.0) / 15.0 - 1.0) * 0.2;
    float across = mix(-0.45, 0.45, right);
    pos.xz += 0.5 + offsetXZ * (sprite >= 12 ? 0.3 : 0.5) + vec2(across, mod(packedSide, 8.0) < 4.0 ? across : -across);
    vec4 tile = am_plant[sprite];
    return mix(tile.xy, tile.zw, vec2(right, bottom));
}
bool inside(vec2 uv, vec4 rect) {
    return all(greaterThanEqual(uv,rect.xy)) && all(lessThanEqual(uv,rect.zw));
}
void main() {
    if (am_farOrigin.w != 0.0) {
        vec3 pos = gl_Vertex.xyz + am_farOrigin.xyz;
        int face = int(gl_MultiTexCoord0.w);
        int kind = face & 255;
        vec2 plantUV = vec2(0.0);
        if (kind >= 16) plantUV = sprout(pos, kind - 16);
        if (kind == 12) pos.y -= 1.0 / 9.0 + 0.001;
        vec4 view = gl_ModelViewMatrix * vec4(pos, 1.0);
        vec4 clip = gl_ProjectionMatrix * view;
        float end = abs(am_farOrigin.w) * 1.5 + 512.0;
        clip.z = ((end + 1.0)*clip.w - 2.0*end) / (end - 1.0);
        gl_Position = clip;
        am_vPos = (gbufferModelViewInverse * view).xyz;
        am_vColor = gl_Color;
        am_vLight = vec4(1.0);
        int packedLight = int(gl_MultiTexCoord0.x);
        am_vLm = vec2(packedLight & 15, (packedLight >> 4) & 15) / 15.0;
        // Real water reads the legacy lightmap with a half-texel offset.
        if (kind == 12) am_vLm = max(am_vLm - 8.0 / 240.0, vec2(0.0));
        // Water is always a top face. Its upper four bits carry floor depth.
        float shoreline = am_farOrigin.w < 0.0
                ? clip.w - gl_ProjectionMatrix[3].z / (gl_ProjectionMatrix[2].z + 1.0) + 0.025 : 1.0;
        am_vUv = vec2(float((face >> 11) & 15), shoreline);
        am_vBlockId = kind == 12 ? 1 : kind == 1 ? 2 : kind == 8 ? 7 : kind == 9 ? 8 : 0;
        if (kind >= 16) {
            am_vBlockId = kind < 28 ? 3 : 4;
            am_vUv = plantUV;
        }
        if (kind == 11 || kind == 15) am_vBlockId = kind == 11 ? 11 : 10;
        am_vEmission = kind == 11 || kind == 15 ? am_vLm.x : 0.0;
        am_vBeyond = 1.0;
        return;
    }
    bool real = am_realOrigin.w != 0.0;
    vec4 view = gl_ModelViewMatrix * vec4(gl_Vertex.xyz + am_realOrigin.xyz, 1.0);
    gl_Position = gl_ProjectionMatrix * view;
    if (real) {
        float end = am_realOrigin.w * 1.5 + 512.0;
        gl_Position.z = ((end + 1.0)*gl_Position.w - 2.0*end) / (end - 1.0);
    }
    am_vPos = (gbufferModelViewInverse * view).xyz;
    am_vColor = gl_Color;
    am_vLight = vec4(1.0);
    am_vLm = clamp((gl_MultiTexCoord1.xy - 8.0) / 240.0, 0.0, 1.0);
    am_vUv = gl_MultiTexCoord0.xy;
    am_vBeyond = 0.0;
    if (real) {
        int kind = int(gl_MultiTexCoord1.z);
        am_vBlockId = kind == 12 ? 1 : kind == 1 ? 2 : kind == 8 ? 7 : kind == 9 ? 8 : kind == 16 ? 3 : kind == 11 ? 11 : kind == 15 ? 10 : 0;
        am_vEmission = kind == 11 || kind == 15 ? am_vLm.x : 0.0;
        // The top of water is the land's: five blocks deep, its tint with the color of the picture in it.
        if (kind == 12 && gl_MultiTexCoord1.w == 1.0) {
            am_vBeyond = 1.0;
            am_vUv = vec2(5.0, 1.0);
            am_vColor = vec4(gl_Color.rgb * stillMean.rgb, gl_Color.a);
        }
        return;
    }
    if (inside(am_vUv, waterStill) || inside(am_vUv, waterFlow)) am_vBlockId = 1;
    else if (nativeMaterialActive != 0)
        am_vBlockId = int(textureLod(nativeMaterials, am_vUv, 0.0).r * 255.0 + 0.5);
    else am_vBlockId = 0;
    am_vEmission = am_vBlockId == 11 ? 1.0 : 0.0;
}
