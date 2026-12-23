#version 330
#extension GL_ARB_separate_shader_objects : require

#include <tiny-diorama:scene.glsl>

layout(location = 0) out vec2 corner;

const vec2 CORNERS[6] = vec2[](vec2(-1, -1), vec2(1, -1), vec2(1, 1), vec2(1, 1), vec2(-1, 1), vec2(-1, -1));

float random(int flake, float salt) {
    return fract(sin(float(flake) * 12.9898 + salt * 78.233) * 43758.5453);
}

// Flakes that fall through the glass ball. Every one repeats after a full loop, so that videos can loop too.
void main() {
    int flake = gl_VertexIndex / 6;
    corner = CORNERS[gl_VertexIndex % 6];
    float turns = 1.0 + floor(random(flake, 1.0) * 2.0);
    float angle = random(flake, 2.0) * 6.2831853;
    float r = sqrt(random(flake, 3.0)) * Globe.y;
    float sway = 6.2831853 * (Globe.z * turns + random(flake, 4.0));
    vec3 pos = vec3(Center.x + cos(angle) * r + sin(sway) * Globe.y * 0.03,
            (Globe.x + Globe.y) * fract(random(flake, 5.0) - Globe.z * turns),
            Center.z + sin(angle) * r + cos(sway) * Globe.y * 0.03);
    if (length(pos - vec3(Center.x, Globe.x, Center.z)) > Globe.y * 0.96) {
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        return;
    }
    vec3 right = normalize(cross(CameraDir.xyz, vec3(0.0, 1.0, 0.0)));
    vec3 up = cross(right, CameraDir.xyz);
    float size = Globe.y * (0.0045 + 0.0055 * random(flake, 6.0));
    gl_Position = ViewProj * vec4(pos + (right * corner.x + up * corner.y) * size, 1.0);
}
