#version 330 core
uniform mat4 gbufferProjectionInverse;
out vec3 am_vDir;
void main() {
    vec2 corner = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    vec2 ndc = corner * 2.0 - 1.0;
    gl_Position = vec4(ndc, 0.0, 1.0);
    am_vDir = (gbufferProjectionInverse * vec4(ndc, 1.0, 1.0)).xyz;
}
