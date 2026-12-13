// Ported from @kawarp/core (https://github.com/better-lyrics/kawarp):
//
// MIT License
//
// Copyright (c) 2026 Better Lyrics
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files (the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in all
// copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
// SOFTWARE.
//

// The Dynamic player background, from Android's DynamicBackground.kt. Kawarp's domain-warp and output
// passes in one colour effect that samples the tinted, blurred 128 x 128 cover; SwiftUI crossfades two
// of them where Android blends two textures.

#include <metal_stdlib>
#include <SwiftUI/SwiftUI_Metal.h>
using namespace metal;

constant float DITHERING = 0.008;
// How much a full-strength beat zooms the cover in and brightens it; BEAT_BRIGHTNESS is also
// DynamicBackground.beatBrightnessBoost, which the Now Playing scrim allows for.
constant float BEAT_ZOOM = 0.06;
constant float BEAT_BRIGHTNESS = 0.12;

static float3 mod289(float3 x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }
static float2 mod289(float2 x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }
static float3 permute(float3 x) { return mod289(((x * 34.0) + 1.0) * x); }

static float snoise(float2 v) {
    const float4 C = float4(0.211324865405187, 0.366025403784439, -0.577350269189626, 0.024390243902439);
    float2 i = floor(v + dot(v, C.yy));
    float2 x0 = v - i + dot(i, C.xx);
    float2 i1 = (x0.x > x0.y) ? float2(1.0, 0.0) : float2(0.0, 1.0);
    float4 x12 = x0.xyxy + C.xxzz;
    x12.xy -= i1;
    i = mod289(i);
    float3 p = permute(permute(i.y + float3(0.0, i1.y, 1.0)) + i.x + float3(0.0, i1.x, 1.0));
    float3 m = max(0.5 - float3(dot(x0, x0), dot(x12.xy, x12.xy), dot(x12.zw, x12.zw)), 0.0);
    m = m * m;
    m = m * m;
    float3 x = 2.0 * fract(p * C.www) - 1.0;
    float3 h = abs(x) - 0.5;
    float3 ox = floor(x + 0.5);
    float3 a0 = x - ox;
    m *= 1.79284291400159 - 0.85373472095314 * (a0 * a0 + h * h);
    float3 g;
    g.x = a0.x * x0.x + h.x * x0.y;
    g.yz = a0.yz * x12.xz + h.yz * x12.yw;
    return 130.0 * dot(m, g);
}

static float hash(float3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.zyx + 31.32);
    return fract((p.x + p.y) * p.z);
}

[[ stitchable ]] half4 dynamicBackground(
    float2 position,
    half4 color,
    float4 bounds,
    texture2d<half> cover,
    float time,
    float warp,
    float saturation,
    float brightness,
    float pulse
) {
    constexpr sampler linearClamp(address::clamp_to_edge, filter::linear);
    float2 uv = (position - bounds.xy) / bounds.zw;
    float t = time * 0.05;
    float centerWeight = 1.0 - smoothstep(0.0, 0.7, length(uv - 0.5));
    float n1 = snoise(uv * 0.35 + float2(t, t * 0.7));
    float n2 = snoise(uv * 0.35 + float2(-t * 0.8, t * 0.5) + float2(50.0, 50.0));
    float n3 = snoise(uv * 0.9 + float2(t * 1.2, -t) + float2(100.0, 0.0));
    float n4 = snoise(uv * 0.9 + float2(-t, t * 1.1) + float2(0.0, 100.0));
    float2 offset = float2(n1 * 0.65 + n3 * 0.35, n2 * 0.65 + n4 * 0.35) * centerWeight;

    float2 sampleUV = clamp(uv + offset * warp, 0.0, 1.0);
    sampleUV = (sampleUV - 0.5) * (1.0 - BEAT_ZOOM * pulse) + 0.5;
    float3 rgb = float3(cover.sample(linearClamp, sampleUV).rgb);
    float2 center = uv - 0.5;
    rgb *= 1.0 - dot(center, center) * 0.3;
    float gray = dot(rgb, float3(0.299, 0.587, 0.114));
    rgb = mix(float3(gray), rgb, saturation);
    rgb += (hash(float3(floor(position), floor(time * 60.0))) - 0.5) * DITHERING;
    rgb *= brightness * (1.0 + BEAT_BRIGHTNESS * pulse);
    return half4(half3(clamp(rgb, 0.0, 1.0)), 1.0h);
}
