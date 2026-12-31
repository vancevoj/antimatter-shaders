#version 330 compatibility
// The old terrain renderer supplies position, tint and atlas coordinates through fixed-function arrays.
uniform mat4 gbufferModelViewInverse;
uniform vec4 waterStill, waterFlow;
out vec4 am_vColor, am_vLight;
out vec2 am_vUv, am_vLm;
out vec3 am_vPos;
flat out int am_vBlockId;
out float am_vEmission;
flat out float am_vBeyond;
bool inside(vec2 uv, vec4 rect) {
    return all(greaterThanEqual(uv,rect.xy)) && all(lessThanEqual(uv,rect.zw));
}
void main() {
    vec4 view = gl_ModelViewMatrix * gl_Vertex;
    gl_Position = gl_ProjectionMatrix * view;
    am_vPos = (gbufferModelViewInverse * view).xyz;
    am_vColor = gl_Color;
    am_vLight = vec4(1.0);
    am_vLm = clamp((gl_MultiTexCoord1.xy - 8.0) / 240.0, 0.0, 1.0);
    am_vUv = gl_MultiTexCoord0.xy;
    am_vBlockId = (inside(am_vUv, waterStill) || inside(am_vUv, waterFlow)) ? 1 : 0;
    am_vBeyond = 0.0;
    am_vEmission = 0.0;
}
