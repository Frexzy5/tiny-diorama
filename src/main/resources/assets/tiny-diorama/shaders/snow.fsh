#version 330
#extension GL_ARB_separate_shader_objects : require

#include <tiny-diorama:scene.glsl>

layout(location = 0) in vec2 corner;

layout(location = 0) out vec4 fragColor;

void main() {
    if (dot(corner, corner) > 1.0) {
        discard;
    }
    fragColor = vec4(vec3(0.97, 0.98, 1.0) * Glow.w, 1.0);
}
