#version 330
#extension GL_ARB_separate_shader_objects : require

#include <tiny-diorama:scene.glsl>

uniform sampler2D SceneSampler;
uniform sampler2D GlowSampler;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

float blurSize(float dist) {
    return clamp((abs(dist - Focus.x) - Focus.y) / Focus.z, 0.0, 1.0) * Focus.w;
}

// Depth of field: gathers the neighbours whose own blur reaches this pixel.
void main() {
    vec4 center = texture(SceneSampler, texCoord);
    vec3 color = center.rgb;
    if (Focus.w > 0.5) {
        vec2 pixel = PixelSize.xy;
        float centerSize = blurSize(center.a);
        float total = 1.0;
        float spacing = Focus.w * Focus.w / (2.0 * Look.x);
        float radius = spacing;
        float angle = 0.0;
        for (int i = 0; i < 1024 && radius < Focus.w; i++) {
            angle += 2.3999632;
            vec4 other = texture(SceneSampler, texCoord + vec2(cos(angle), sin(angle)) * pixel * radius);
            float size = blurSize(other.a);
            if (other.a > center.a) {
                size = clamp(size, 0.0, centerSize * 2.0);
            }
            color += mix(color / total, other.rgb, smoothstep(radius - 0.5, radius + 0.5, size));
            total += 1.0;
            radius += spacing / radius;
        }
        color /= total;
    }

    // Even a tiny flame should be noticed, but a lake of lava must not drown the picture.
    vec3 glow = texture(GlowSampler, texCoord).rgb;
    glow *= Glow.x / (max(glow.r, max(glow.g, glow.b)) + 0.022);
    color = 1.0 - (1.0 - min(color, 1.0)) * (1.0 - min(glow, 1.0));

    // Toys are painted in stronger colours than the real thing.
    float grey = dot(color, vec3(0.299, 0.587, 0.114));
    color = max(mix(vec3(grey), color, Look.y), 0.0);
    color = mix(color, color * color * (3.0 - 2.0 * color), 0.18);
    vec2 d = texCoord - 0.5;
    color *= 1.0 - Look.w * smoothstep(0.15, 0.6, dot(d, d) * 1.4);
    fragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
}
