#version 330

#moj_import <tiny-diorama:scene.glsl>

in vec2 corner;

out vec4 fragColor;

void main() {
    if (dot(corner, corner) > 1.0) {
        discard;
    }
    fragColor = vec4(vec3(0.97, 0.98, 1.0) * Glow.w, 1.0);
}
