#version 330
#extension GL_ARB_separate_shader_objects : require

#include <tiny-diorama:scene.glsl>

uniform sampler2D GlowSampler;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

// A tight core with a wide, faint halo.
void main() {
#ifdef VERTICAL
    vec2 pixel = vec2(0.0, dFdy(texCoord.y));
#else
    vec2 pixel = vec2(dFdx(texCoord.x), 0.0);
#endif
    float core = Glow.z;
    float halo = core * 2.6;
    vec3 sum = vec3(0.0);
    float total = 0.0;
    for (int i = -24; i <= 24; i++) {
        float d = float(i) / 24.0 * halo * 2.8;
        float weight = exp(-d * d / (2.0 * core * core)) + 0.3 * exp(-d * d / (2.0 * halo * halo));
        sum += texture(GlowSampler, texCoord + pixel * d).rgb * weight;
        total += weight;
    }
    fragColor = vec4(sum / total, 1.0);
}
