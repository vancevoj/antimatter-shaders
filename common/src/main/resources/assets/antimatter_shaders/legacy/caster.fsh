#version 330 compatibility
uniform sampler2D blocks;
in vec2 uv;
flat in int distant;
void main() {
    if (distant == 0 && texture(blocks, uv).a < .1) discard;
}
