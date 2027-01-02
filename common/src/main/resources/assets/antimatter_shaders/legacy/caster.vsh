#version 330 compatibility
uniform mat4 cameraInverse, sunProjection;
uniform vec4 farOrigin;
out vec2 uv;
flat out int distant;
void main() {
    distant = farOrigin.w > 0.0 ? 1 : 0;
    uv = gl_MultiTexCoord0.xy;
    // Both origins are relative to the entity. Include the eye, bob and third-person
    // offset for distant surfaces just as the terrain pass does.
    vec4 point = distant == 1 ? vec4(gl_Vertex.xyz + farOrigin.xyz, 1.0) : gl_Vertex;
    gl_Position = sunProjection * cameraInverse * gl_ModelViewMatrix * point;
}
