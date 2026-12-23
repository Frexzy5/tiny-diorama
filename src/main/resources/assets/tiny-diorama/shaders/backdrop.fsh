#version 330
#extension GL_ARB_separate_shader_objects : require

#include <tiny-diorama:scene.glsl>

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

// A seamless photo studio: a table that fades into the background, without a horizon.
void main() {
    vec3 dir = normalize(worldPosition(texCoord, 0.5) - CameraPos.xyz);
    vec3 back = BackColor.rgb * (1.04 - 0.14 * texCoord.y);
    vec3 color = back;
    float depth = 0.0;
    if (dir.y < -0.0001) {
        vec3 hit = CameraPos.xyz + dir * ((CameraDir.w - CameraPos.y) / dir.y);
        float r = length(hit.xz - Center.xz) / Center.w;
        color = mix(TableColor.rgb * (1.06 - 0.08 * r), back, smoothstep(1.0, 4.5, r));
        vec4 clip = ViewProj * vec4(hit, 1.0);
        depth = clamp(textureDepth(clip.z / clip.w), 0.0, 1.0);
    }
    gl_FragDepth = depth;
    fragColor = vec4(color, 1.0);
}
