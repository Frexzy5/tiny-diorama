#version 330
#extension GL_ARB_separate_shader_objects : require

#include <tiny-diorama:scene.glsl>

uniform sampler2D ColorSampler;
uniform sampler2D DepthSampler;
uniform sampler2D ShadowSampler;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

float occlusion(vec3 pos, bool empty) {
    vec3 normal = cross(dFdx(pos), dFdy(pos));
    float len = length(normal);
    normal = len > 0.0 ? normal / len : vec3(0.0, 1.0, 0.0);
    if (dot(normal, CameraPos.xyz - pos) < 0.0) {
        normal = -normal;
    }
    bool table = pos.y < CameraDir.w + 0.02;
    // The further away the thing that casts it, the softer the shadow; on the table it is always far away.
    float radius = (table ? 0.018 * Center.w + 0.15 : 0.07) / Look.z;
    vec4 clip = ShadowViewProj * vec4(pos + normal * 0.09 + SunDir.xyz * 0.05, 1.0);
    vec2 uv = clip.xy * 0.5 + 0.5;
    // Nothing there, or nothing around that could cast a shadow.
    if (empty || uv.x < -radius || uv.y < -radius || uv.x > 1.0 + radius || uv.y > 1.0 + radius) {
        return 0.0;
    }
    float own = textureDepth(clip.z);
    float noise = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715)))) * 6.2831853;
    float hidden = 0.0;
    for (int i = 0; i < 20; i++) {
        float r = sqrt((float(i) + 0.5) / 20.0) * radius;
        float a = float(i) * 2.3999632 + noise;
        vec2 p = uv + vec2(cos(a), sin(a)) * r;
        if (p.x > 0.0 && p.y > 0.0 && p.x < 1.0 && p.y < 1.0) {
            // 0 means that nothing is there; the table reaches further than the shadow map.
            float caster = textureLod(ShadowSampler, p, 0.0).r;
            if (caster > 0.0 && caster > own + 0.0002) {
                hidden += 1.0;
            }
        }
    }
    return hidden / 20.0;
}

float softbox(vec3 dir, vec3 light) {
    vec3 side = normalize(cross(light, vec3(0.0, 1.0, 0.0)));
    vec3 up = cross(side, light);
    vec2 p = vec2(dot(dir, side), dot(dir, up));
    float frame = smoothstep(0.02, 0.035, abs(p.x)) * smoothstep(0.02, 0.035, abs(p.y));
    return step(0.0, dot(dir, light)) * smoothstep(0.24, 0.21, abs(p.x)) * smoothstep(0.3, 0.27, abs(p.y)) * frame;
}

// Lays the glass of the snow globe over the picture. Returns the distance at which it should be in focus.
float glass(inout vec3 color, vec3 pos, float dist) {
    vec3 middle = vec3(Center.x, Globe.x, Center.z);
    vec3 dir = normalize(pos - CameraPos.xyz);
    float reach = length(pos - CameraPos.xyz);
    vec3 from = CameraPos.xyz - middle;
    float b = dot(from, dir);
    float root = b * b - dot(from, from) + Globe.y * Globe.y;
    if (root <= 0.0) {
        return dist;
    }
    root = sqrt(root);
    float seen = 0.0;
    vec3 light = vec3(0.9, 0.95, 1.0) * Glow.w;
    vec3 back = CameraPos.xyz + dir * (root - b);
    if (root - b < reach && back.y > 0.0) {
        float rim = pow(1.0 - root / Globe.y, 3.0) * 0.35;
        color = mix(color, light, rim);
        seen = rim;
    }
    vec3 front = CameraPos.xyz + dir * (-b - root);
    if (-b - root < reach && front.y > 0.0) {
        vec3 normal = (front - middle) / Globe.y;
        float rim = 0.035 + 0.6 * pow(1.0 - root / Globe.y, 3.5);
        vec3 bounce = reflect(dir, normal);
        // The lamp stands next to the camera, so its reflection stays at the upper left.
        vec3 right = normalize(cross(CameraDir.xyz, vec3(0.0, 1.0, 0.0)));
        vec3 lamp = normalize(-CameraDir.xyz * 0.55 - right * 0.75 + cross(right, CameraDir.xyz) * 0.75);
        float shine = softbox(bounce, lamp) * 0.4;
        color = mix(color, light, clamp(rim + shine, 0.0, 1.0));
        seen = max(seen, max(rim, shine));
    }
    float own = dot(middle - CameraPos.xyz, CameraDir.xyz);
    return mix(dist, own, smoothstep(0.08, 0.3, seen));
}

// Adds the shadows and stores the distance to the camera next to the colour.
void main() {
    vec3 color = texture(ColorSampler, texCoord).rgb;
    float depth = texture(DepthSampler, texCoord).r;
    vec3 pos = worldPosition(texCoord, max(depth, 0.00001));
    float shadow = occlusion(pos, depth <= 0.00001) * SunDir.w;
    color *= mix(vec3(1.0), ShadowColor.rgb, shadow);
    float dist = dot(pos - CameraPos.xyz, CameraDir.xyz);
    if (Globe.w > 0.5) {
        dist = glass(color, pos, dist);
    }
    fragColor = vec4(color, dist);
}
