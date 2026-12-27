package com.glassiphy.tabbar.core.shaders

const val MAX_GLASS_GROUP_PLATTERS = 8

/**
 * Verbatim 1:1 GLSL ES 3.00 shaders ported directly from:
 *   liquid-glass/core/shaders/{common,sdfElement,glass,sdfEffect,filters,whiteGlass}.glsl.js
 *
 * WebGL2 IS OpenGL ES 3.0, so every formula, matrix, SDF continuous-corner quartic,
 * 5-tap spectral dispersion, 4-lobe specular highlight, and 9-tap binomial pyramid is identical.
 */
object Shaders {

    const val FULLSCREEN_VERTEX_GLSL = """#version 300 es
precision highp float;
out vec2 vUv;
void main() {
    vec2 pos = vec2(float(gl_VertexID & 1), float((gl_VertexID >> 1) & 1));
    vUv = pos;
    gl_Position = vec4(pos * 2.0 - 1.0, 0.0, 1.0);
}
"""

    private const val COMMON_GLSL = """
const float kInverseSqrt2 = 0.70710678;

const float kContinuousCornerExpansion = 1.516390;
const float kContinuousCornerInset = kContinuousCornerExpansion - 1.0;
const float kContinuousCornerInverseExpansion = 1.0 / kContinuousCornerExpansion;
const float kContinuousCornerCircularOffset = 1.0 - kContinuousCornerInverseExpansion;
const float kContinuousCornerBlendScale = 1.0 / kContinuousCornerInset;
const float kContinuousCornerBlendOffset = kContinuousCornerExpansion / (kContinuousCornerExpansion - 1.0);
const float kContinuousCornerBlendHalfOffset = 0.5 * kContinuousCornerBlendOffset;

vec2 continuousCornerBlend(vec2 halfSize, float radius) {
    float expandedRadius = abs(radius) * kContinuousCornerExpansion;
    if (expandedRadius <= 0.0) {
        return vec2(0.0);
    }
    return clamp(
        kContinuousCornerBlendOffset - kContinuousCornerBlendHalfOffset * (2.0 * halfSize) / expandedRadius,
        0.0,
        1.0
    );
}

float saturate(float v) {
    return clamp(v, 0.0, 1.0);
}

vec2 saturate(vec2 v) {
    return clamp(v, vec2(0.0), vec2(1.0));
}

vec3 saturate(vec3 v) {
    return clamp(v, vec3(0.0), vec3(1.0));
}

vec4 saturate(vec4 v) {
    return clamp(v, vec4(0.0), vec4(1.0));
}

float continuousCornerQuartic(float t) {
    return (((-0.5398552 * t + 1.8142069) * t - 1.9336953) * t + 0.3369532) * t + 0.4460091;
}

float continuousCornerCircularRadius(vec2 u) {
    vec2 circular = max(kContinuousCornerExpansion * u - kContinuousCornerInset, vec2(0.0));
    return kContinuousCornerInverseExpansion * length(circular) + kContinuousCornerCircularOffset;
}

float complementaryErrorApprox(float x) {
    float ax = abs(x);
    float t = 1.0 / (1.0 + 0.3275911 * ax);
    float poly =
        ((((1.061405429 * t - 1.453152027) * t + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t;
    float tail = poly * exp(-ax * ax);
    return x >= 0.0 ? tail : 2.0 - tail;
}

float gaussianShadowFalloff(float z) {
    float clamped = clamp(z, -2.0, 2.0);
    float erfMag = 1.0 - complementaryErrorApprox(abs(clamped));
    float signedErf = clamped >= 0.0 ? erfMag : -erfMag;
    return saturate(0.5 - 0.5023498 * signedErf);
}
"""

    private const val SDF_ELEMENT_GLSL = """
vec3 sdfCorner(vec2 p, vec2 halfSize, float radius, vec2 blend) {
    float absRadius = abs(radius);
    float extent = absRadius * kContinuousCornerExpansion;
    float inset = mix(extent, absRadius, max(blend.x, blend.y));
    vec2 q = p - halfSize + inset;
    vec2 u = abs(max(vec2(0.0), (p - halfSize + extent) / max(extent, 1e-6)));
    float magnitude = length(u);
    float hi = max(u.x, u.y);
    float lo = min(u.x, u.y);
    float t = (hi > 0.0) ? saturate(lo / hi) : 0.0;
    float continuous = magnitude + 1.0 - 1.0 / max(1.0 - t * t * saturate(magnitude) * continuousCornerQuartic(t), 1e-6);
    float circular = continuousCornerCircularRadius(u);
    float alongX = mix(continuous, circular, blend.x);
    float alongY = mix(continuous, circular, blend.y);
    float axisSign = (u.y > u.x) ? 1.0 : -1.0;
    float contourOffset = mix(alongX, alongY, saturate(0.5 - axisSign + axisSign * t)) - 1.0;

    vec2 outside = max(vec2(0.0), q);
    float squared = dot(outside, outside);
    vec2 gradient = (q.x > q.y) ? vec2(1.0, 0.0) : vec2(0.0, 1.0);
    if (squared > 0.0) {
        vec2 normal = outside / sqrt(squared);
        if (normal.x + normal.y > 0.0) {
            gradient = normal;
        }
    }
    float distance = min(max(q.x, q.y), 0.0) + extent * contourOffset;
    return vec3(distance, gradient);
}

vec4 sdfElementTexel(
    vec2 p,
    vec2 halfSize,
    float radius,
    vec2 blend,
    float ovalization
) {
    vec3 shape = sdfCorner(abs(p), halfSize, radius, blend);
    vec2 signs = vec2((p.x >= 0.0) ? 1.0 : -1.0, (p.y >= 0.0) ? 1.0 : -1.0);
    shape = vec3(shape.x, shape.yz * signs);
    vec2 ellipse = vec2(p.x, halfSize.x * p.y / max(halfSize.y, 1e-6));
    float ellipseSquared = dot(ellipse, ellipse);
    vec2 radial = (ellipseSquared > 0.0) ? (ellipse * inversesqrt(ellipseSquared)) : shape.yz;
    vec2 mixed = mix(shape.yz, radial, ovalization);
    float mixedSquared = dot(mixed, mixed);
    vec2 normalized = (mixedSquared > 0.0) ? (mixed * inversesqrt(mixedSquared)) : shape.yz;
    return vec4(shape.x, normalized, 1.0);
}

vec4 sdfUnion(vec4 source, vec4 destination, float smoothness) {
    if (destination.w < 0.5) {
        return vec4(source.xyz, 1.0);
    }
    vec2 normalDiff = source.yz - destination.yz;
    float opposition = min(1.0, 0.25 * dot(normalDiff, normalDiff));
    float k = 1.5 * smoothness * opposition;
    if (k <= 1e-5) {
        return (source.x <= destination.x) ? vec4(source.xyz, 1.0) : vec4(destination.xyz, 1.0);
    }
    float h = max(k - abs(source.x - destination.x), 0.0) / k;
    float distance = min(source.x, destination.x) - (1.0 / 6.0) * k * h * h * h;
    float halfH2 = 0.5 * h * h;
    float sourceWeight = (source.x <= destination.x) ? (1.0 - halfH2) : halfH2;
    return vec4(distance, mix(destination.yz, source.yz, sourceWeight), 1.0);
}
"""

    const val BLIT_FRAG_GLSL = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uTexture;
uniform float uOpacity;
void main() {
    fragColor = texture(uTexture, vUv) * uOpacity;
}
"""

    const val GLASS_BACKGROUND_FRAG_GLSL = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uSource;
uniform vec2 uViewportSize;
uniform vec2 uCenter;
uniform vec2 uHalfSize;
uniform float uCornerRadius;
uniform float uOvalization;
uniform float uOpacity;

uniform vec4 uUvMatrix;
uniform vec4 uRefraction;
uniform vec4 uOuterAndBlur;
uniform vec4 uBlurDistances;
uniform vec4 uBlurWidths;
uniform vec4 uBlurFill;
uniform vec4 uFaceMatrix0;
uniform vec4 uFaceMatrix1;
uniform vec4 uFaceMatrix2;
uniform vec4 uFaceAndClamp;
uniform vec4 uBleedMatrix0;
uniform vec4 uBleedMatrix1;
uniform vec4 uBleedMatrix2;
uniform vec4 uBleedParams;
uniform vec4 uBleedBand;
uniform vec4 uDispersion;
uniform vec4 uDirections;
uniform vec4 uRimGeometry;
uniform vec4 uRimStyle;
uniform vec4 uRingGeometry;
uniform vec4 uRingStyle;
uniform vec4 uShadowGeometry;
uniform vec4 uShadowBackdrop;
uniform vec4 uShadowMatrix0;
uniform vec4 uShadowMatrix1;
uniform vec4 uShadowMatrix2;
uniform vec4 uShadowBlend;
uniform vec4 uToneHold;
uniform int uFlags;

$COMMON_GLSL
$SDF_ELEMENT_GLSL

const float kEps = 1e-6;
const float kWidthFloor = 1e-4;
const vec3 kRec709Luma = vec3(0.2126, 0.7152, 0.0722);

const int kGlassFlagRefraction     = 1 << 0;
const int kGlassFlagBlurFill       = 1 << 1;
const int kGlassFlagBleed          = 1 << 2;
const int kGlassFlagRimHighlight   = 1 << 3;
const int kGlassFlagRingShadow     = 1 << 4;
const int kGlassFlagDropShadow     = 1 << 5;
const int kGlassFlagDispersion     = 1 << 6;

struct GlassSurface {
    vec2 sourceUV;
    vec2 shadowField;
    vec2 ringField;
    float distance;
    float aaWidth;
    vec2 normal;
    float coverage;
    float shapeWeight;
    vec2 uvAxis;
};

vec2 projectNormalToUV(vec2 normal, vec4 uvMatrix) {
    return vec2(dot(uvMatrix.xy, normal), -dot(uvMatrix.zw, normal));
}

vec2 dispersionAxisUV(vec2 normal, vec2 dirCS, vec4 uvMatrix) {
    vec2 tangent = vec2(-normal.y, normal.x);
    return projectNormalToUV(tangent * dirCS.x + normal * dirCS.y, uvMatrix);
}

float bevelDisplacement(float depth, float offset, float amount, float height) {
    if (amount == 0.0) {
        return 0.0;
    }
    float effectiveDepth = depth - offset;
    if (height <= 0.0) {
        return effectiveDepth <= 0.0 ? amount : 0.0;
    }
    float u = saturate(effectiveDepth / height);
    return amount * (1.0 - sqrt(max(0.0, u * (2.0 - u))));
}

float hermiteRamp(float x, float edge0, float edge1) {
    float span = edge1 - edge0;
    if (abs(span) < kEps) {
        return x >= edge0 ? 1.0 : 0.0;
    }
    float t = saturate((x - edge0) / span);
    return t * t * (3.0 - 2.0 * t);
}

float blurSigmaToLod(float sigma) {
    if (sigma <= 0.0) {
        return 0.0;
    }
    return 0.5 * log2(max(1.0, 1.0 + (12.0 / 11.0) * sigma * sigma));
}

float evaluateLayeredBlurSigma(float d, vec4 dists, vec4 widths, float baseSigma) {
    float w = widths.x;
    if (d > dists.x) {
        if (d < dists.y) {
            float span = dists.y - dists.x;
            w = span > kEps ? mix(widths.x, widths.y, (d - dists.x) / span) : widths.y;
        } else if (d < dists.z) {
            float span = dists.z - dists.y;
            w = span > kEps ? mix(widths.y, widths.z, (d - dists.y) / span) : widths.z;
        } else if (d < dists.w) {
            float span = dists.w - dists.z;
            w = span > kEps ? mix(widths.z, widths.w, (d - dists.z) / span) : widths.w;
        } else {
            w = widths.w;
        }
    }
    return baseSigma * w;
}

vec4 sampleBackdrop(vec2 uv, float lod) {
    return textureLod(uSource, clamp(uv, vec2(0.001), vec2(0.999)), lod);
}

vec3 unpremultiplySafe(vec4 color) {
    return color.rgb / max(color.a, kEps);
}

vec3 applyColorMatrix3x4(vec3 rgb, vec4 row0, vec4 row1, vec4 row2) {
    return vec3(dot(rgb, row0.xyz), dot(rgb, row1.xyz), dot(rgb, row2.xyz)) + vec3(row0.w, row1.w, row2.w);
}

vec3 applyLuminanceCeiling(vec3 rgb, float maxLuma) {
    if (maxLuma >= 0.9999) {
        return rgb;
    }
    float luma = max(dot(rgb, kRec709Luma), 0.0);
    float scale = maxLuma / max(maxLuma + (1.0 - maxLuma) * luma, kEps);
    return rgb * scale;
}

vec3 applyFaceTransfer(vec3 rgb) {
    vec3 rolled = applyLuminanceCeiling(rgb, uFaceAndClamp.y);
    return applyColorMatrix3x4(rolled, uFaceMatrix0, uFaceMatrix1, uFaceMatrix2);
}

vec4 sampleSpectralDispersion(vec2 center, vec2 offset, float lod) {
    if (dot(offset, offset) < 1e-12) {
        return sampleBackdrop(center, lod);
    }
    float taps[5] = float[5](-1.0, -0.5, 0.0, 0.5, 1.0);
    vec3 weights[5] = vec3[5](
        vec3(0.00, 0.00, 0.65),
        vec3(0.00, 0.25, 0.35),
        vec3(0.00, 0.50, 0.00),
        vec3(0.35, 0.25, 0.00),
        vec3(0.65, 0.00, 0.00)
    );
    vec3 accumRGB = vec3(0.0);
    float accumAlpha = 0.0;
    for (int i = 0; i < 5; ++i) {
        vec4 s = sampleBackdrop(center + taps[i] * offset, lod);
        accumRGB += unpremultiplySafe(s) * weights[i];
        accumAlpha += s.a;
    }
    float meanAlpha = accumAlpha * 0.2;
    return vec4(accumRGB * meanAlpha, meanAlpha);
}

float evaluateRimHighlight(GlassSurface surface) {
    float height = uRimGeometry.x;
    float amount = uRimGeometry.w;
    if (height <= 0.0 || amount <= 0.0 || surface.shapeWeight <= 0.0) {
        return 0.0;
    }
    float offset = uRimGeometry.y;
    float shifted = offset + surface.distance;
    float depth = -shifted;
    float halfWidth = surface.aaWidth * 0.5;
    bool exteriorStroke = (offset < 0.0) && (abs(height + offset) < 1e-3);
    if (shifted >= halfWidth || (exteriorStroke ? (surface.coverage >= 1.0) : (depth >= height + halfWidth))) {
        return 0.0;
    }
    float invWidth = 1.0 / surface.aaWidth;
    float outerEdge = saturate(depth * invWidth + 0.5);
    float innerEdge = 1.0 - surface.coverage;
    float radial = 1.0;
    if (!exteriorStroke) {
        innerEdge = saturate((height - depth) * invWidth + 0.5);
        float t = 1.0 - saturate(depth / height);
        radial = t * t * (3.0 - 2.0 * t);
    }
    float envelope = radial * surface.shapeWeight * innerEdge * outerEdge;

    float cosSpread = uRimGeometry.z;
    float alignment = abs(dot(uDirections.zw, surface.normal));
    float lobe = saturate((alignment - cosSpread) / max(1.0 - cosSpread, kEps));
    float angular = pow(lobe, 1.0 + amount);
    return envelope * angular;
}

float evaluateRingShadow(GlassSurface surface) {
    float opacity = uRingStyle.x;
    float interiorMask = uRingStyle.y;
    if (opacity <= 0.0 || (surface.coverage <= 0.0 && interiorMask >= 1.0)) {
        return 0.0;
    }
    float invRadius = 1.0 / max(uRingGeometry.w, kEps);
    float r0 = surface.ringField.x * invRadius;
    float r1 = r0 + uRingGeometry.z * invRadius;
    float band = saturate(
        gaussianShadowFalloff(r0 * kInverseSqrt2) - gaussianShadowFalloff(r1 * kInverseSqrt2)
    );
    return opacity * surface.ringField.y * band * mix(1.0, surface.coverage, interiorMask);
}

vec4 evaluateDropShadow(GlassSurface surface, out float shadowCoverage) {
    shadowCoverage = 0.0;
    if (surface.coverage >= 1.0 || uShadowGeometry.w <= 0.0) {
        return vec4(0.0);
    }
    float invRadius = 1.0 / max(uShadowGeometry.z, kEps);
    float falloff = gaussianShadowFalloff(surface.shadowField.x * invRadius);
    shadowCoverage = falloff * surface.shadowField.y * uShadowGeometry.w;
    vec4 shadowTint = vec4(uShadowMatrix0.w, uShadowMatrix1.w, uShadowMatrix2.w, uShadowBlend.y);
    return shadowTint * shadowCoverage;
}

vec4 evaluateFaceLayer(GlassSurface surface) {
    if (surface.coverage <= 0.0) {
        return vec4(0.0);
    }
    bool hasRefraction = (uFlags & kGlassFlagRefraction) != 0;
    bool hasBlurFill = (uFlags & kGlassFlagBlurFill) != 0;
    bool hasBleed = (uFlags & kGlassFlagBleed) != 0;
    bool hasDispersion = (uFlags & kGlassFlagDispersion) != 0;

    float depth = -surface.distance;
    float baseSigma = uOuterAndBlur.w;
    vec4 primarySample;

    if (hasRefraction || hasDispersion) {
        float innerShift = bevelDisplacement(depth, 0.0, uRefraction.x, uRefraction.y);
        float sigma = evaluateLayeredBlurSigma(surface.distance + innerShift, uBlurDistances, uBlurWidths, baseSigma);
        float lod = blurSigmaToLod(sigma);
        vec2 refractedUV = surface.sourceUV + innerShift * surface.uvAxis;
        if (hasDispersion) {
            float amp = bevelDisplacement(depth, uDispersion.z, uDispersion.x, uDispersion.y);
            vec2 dispDir = dispersionAxisUV(surface.normal, uDirections.xy, uUvMatrix);
            primarySample = sampleSpectralDispersion(refractedUV, amp * dispDir, lod);
        } else {
            primarySample = sampleBackdrop(refractedUV, lod);
        }
    } else {
        float lod = blurSigmaToLod(baseSigma * uBlurWidths.x);
        primarySample = sampleBackdrop(surface.sourceUV, lod);
    }

    vec4 face = vec4(unpremultiplySafe(primarySample), 1.0);

    if (hasBlurFill) {
        float fillLod = blurSigmaToLod(uBlurFill.x);
        vec3 fillRGB = unpremultiplySafe(sampleBackdrop(surface.sourceUV, fillLod));
        float darken = uBlurFill.y;
        float lighten = uBlurFill.z;
        vec3 blended =
            lighten * max(face.rgb, fillRGB) + darken * min(face.rgb, fillRGB) + (1.0 - darken - lighten) * face.rgb;
        face = vec4(mix(blended, fillRGB, uBlurFill.w), 1.0);
    }

    if (hasRefraction && uOuterAndBlur.z > 0.0) {
        float mixFactor = hermiteRamp(surface.distance, uOuterAndBlur.x, uOuterAndBlur.y);
        if (mixFactor > 0.0) {
            float outerShift = bevelDisplacement(depth, 0.0, uRefraction.z, uRefraction.w);
            float outerSigma =
                evaluateLayeredBlurSigma(surface.distance + outerShift, uBlurDistances, uBlurWidths, baseSigma);
            vec2 outerUV = surface.sourceUV + outerShift * surface.uvAxis;
            vec4 outerSample = sampleBackdrop(outerUV, blurSigmaToLod(outerSigma));
            face = mix(face, vec4(unpremultiplySafe(outerSample), outerSample.a), uOuterAndBlur.z * mixFactor);
        }
    }

    float faceOpacity = uFaceAndClamp.x;
    if (faceOpacity > 0.0) {
        face = vec4(mix(face.rgb, applyFaceTransfer(face.rgb), faceOpacity), face.a);
    }

    if (hasBleed) {
        float band = hermiteRamp(surface.distance, uBleedBand.x, uBleedBand.y);
        if (band > 0.0) {
            float bleedShift = bevelDisplacement(depth, 0.0, uBleedParams.x, uBleedParams.y);
            vec2 bleedUV = surface.sourceUV + bleedShift * surface.uvAxis;
            float bleedLod = blurSigmaToLod(uBleedParams.z);
            vec3 bleedSrc = unpremultiplySafe(sampleBackdrop(bleedUV, bleedLod));
            vec3 bleedRGB = applyColorMatrix3x4(bleedSrc, uBleedMatrix0, uBleedMatrix1, uBleedMatrix2);
            float luma = saturate(dot(face.rgb, kRec709Luma));
            float tone = uBleedBand.z > 0.5 ? luma : (1.0 - luma);
            float weight = band * (tone * tone * tone) * uBleedParams.w;
            face = vec4(mix(face.rgb, bleedRGB, weight), face.a);
        }
    }

    return face;
}

vec4 applyRimLighting(vec4 composited, float highlight, GlassSurface surface) {
    vec3 rgb = composited.rgb;
    vec3 backdrop = vec3(0.0);
    if (composited.a < 1.0) {
        backdrop = unpremultiplySafe(sampleBackdrop(surface.sourceUV, 0.0));
        vec3 exterior = backdrop;
        float faceOpacity = uFaceAndClamp.x;
        if (faceOpacity > 0.0) {
            vec3 transferred = applyFaceTransfer(backdrop);
            exterior = mix(backdrop, transferred, faceOpacity * highlight);
        }
        rgb = exterior * (1.0 - composited.a) + composited.rgb;
    }
    float bias = uRimStyle.x * highlight;
    vec3 lit = bias < 0.0 ? (rgb * exp(2.0 * bias)) : (vec3(1.0) - (vec3(1.0) - rgb) * exp(-2.0 * bias));
    float extension = uRimStyle.y * highlight;
    float litAlpha = composited.a + (1.0 - composited.a) * extension;
    return vec4(lit - (1.0 - litAlpha) * backdrop, litAlpha);
}

void main() {
    vec2 logicalPos = vec2(vUv.x * uViewportSize.x, (1.0 - vUv.y) * uViewportSize.y);
    vec2 sdfPoint = logicalPos - uCenter;
    vec2 blend = continuousCornerBlend(uHalfSize, uCornerRadius);
    vec4 element = sdfElementTexel(sdfPoint, uHalfSize, uCornerRadius, blend, uOvalization);
    float d = element.x;
    float fw = max(fwidth(d), kWidthFloor);
    float cov = element.w * saturate(-d / fw + 0.5);
    vec2 normal = element.yz;

    bool hasRim = (uFlags & kGlassFlagRimHighlight) != 0;
    bool hasRing = (uFlags & kGlassFlagRingShadow) != 0;
    bool hasShadow = (uFlags & kGlassFlagDropShadow) != 0;

    vec2 shadowField = vec2(0.0);
    if (hasShadow && cov < 1.0) {
        shadowField = sdfElementTexel(sdfPoint + uShadowGeometry.xy, uHalfSize, uCornerRadius, blend, uOvalization).xw;
    }
    vec2 ringField = vec2(0.0);
    if (hasRing && (cov > 0.0 || uRingStyle.y < 1.0)) {
        ringField = sdfElementTexel(sdfPoint + uRingGeometry.xy, uHalfSize, uCornerRadius, blend, uOvalization).xw;
    }

    GlassSurface surface = GlassSurface(
        vUv,
        shadowField,
        ringField,
        d,
        fw,
        normal,
        cov,
        1.0,
        projectNormalToUV(normal, uUvMatrix)
    );

    float highlight = hasRim ? evaluateRimHighlight(surface) : 0.0;
    float ring = hasRing ? evaluateRingShadow(surface) : 0.0;
    float shadowCoverage = 0.0;
    vec4 shadow = hasShadow ? evaluateDropShadow(surface, shadowCoverage) : vec4(0.0);

    if (cov <= 0.0 && shadowCoverage < kEps && highlight < kEps && ring < kEps) {
        discard;
    }

    vec4 face = evaluateFaceLayer(surface);
    vec4 composited = mix(shadow, face, cov);
    if (hasRing && ring > 0.0) {
        composited = composited * (1.0 - ring) + vec4(0.0, 0.0, 0.0, ring);
    }
    if (hasRim && highlight > kEps) {
        composited = applyRimLighting(composited, highlight, surface);
    }
    fragColor = composited * uOpacity;
}
"""

    const val GLASS_FOREGROUND_FRAG_GLSL = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uSource;
uniform vec2 uViewportSize;
uniform vec2 uCenter;
uniform vec2 uHalfSize;
uniform float uCornerRadius;
uniform float uOpacity;

uniform vec4 uUvMatrix;
uniform vec4 uRefraction;
uniform vec4 uDispersion;
uniform vec4 uDirections;
uniform vec4 uEdgeFade;

$COMMON_GLSL
$SDF_ELEMENT_GLSL

const float kEps = 1e-6;

vec2 rotate2D(vec2 v, vec2 cs) {
    return vec2(cs.x * v.x - cs.y * v.y, cs.y * v.x + cs.x * v.y);
}

vec2 projectNormalToUV(vec2 normal, vec4 uvMatrix) {
    return vec2(dot(uvMatrix.xy, normal), -dot(uvMatrix.zw, normal));
}

vec2 dispersionAxisUV(vec2 normal, vec2 dirCS, vec4 uvMatrix) {
    vec2 tangent = vec2(-normal.y, normal.x);
    return projectNormalToUV(tangent * dirCS.x + normal * dirCS.y, uvMatrix);
}

float bevelDisplacement(float depth, float offset, float amount, float height) {
    if (amount == 0.0) {
        return 0.0;
    }
    float effectiveDepth = depth - offset;
    if (height <= 0.0) {
        return effectiveDepth <= 0.0 ? amount : 0.0;
    }
    float u = saturate(effectiveDepth / height);
    return amount * (1.0 - sqrt(max(0.0, u * (2.0 - u))));
}

vec4 sampleForegroundSource(vec2 uv) {
    return texture(uSource, clamp(uv, vec2(0.001), vec2(0.999)));
}

vec4 sampleForegroundDispersion(vec2 center, vec2 offset) {
    if (dot(offset, offset) < 1e-12) {
        vec4 s = sampleForegroundSource(center);
        return vec4(s.rgb / max(s.a, kEps), s.a);
    }
    float taps[5] = float[5](-1.0, -0.5, 0.0, 0.5, 1.0);
    vec3 weights[5] = vec3[5](
        vec3(0.00, 0.00, 0.65),
        vec3(0.00, 0.25, 0.35),
        vec3(0.00, 0.50, 0.00),
        vec3(0.35, 0.25, 0.00),
        vec3(0.65, 0.00, 0.00)
    );
    vec3 accumRGB = vec3(0.0);
    float accumAlpha = 0.0;
    for (int i = 0; i < 5; ++i) {
        vec4 s = sampleForegroundSource(center + taps[i] * offset);
        accumRGB += (s.rgb / max(s.a, kEps)) * weights[i];
        accumAlpha += s.a;
    }
    return vec4(accumRGB, accumAlpha * 0.2);
}

void main() {
    vec2 logicalPos = vec2(vUv.x * uViewportSize.x, (1.0 - vUv.y) * uViewportSize.y);
    vec2 sdfPoint = logicalPos - uCenter;
    vec2 blend = continuousCornerBlend(uHalfSize, uCornerRadius);
    vec4 field = sdfElementTexel(sdfPoint, uHalfSize, uCornerRadius, blend, 0.0);
    float d = field.x;
    float fw = fwidth(d);
    if (field.w < 0.001) {
        discard;
    }
    float coverage = saturate(0.5 - d / max(fw, 1e-4)) * field.w;
    if (coverage <= 0.0) {
        discard;
    }
    float depth = -d;
    vec2 normal = field.yz;

    vec2 refractionAxis = projectNormalToUV(rotate2D(normal, uDirections.xy), uUvMatrix);
    float refractionMagnitude = bevelDisplacement(depth, uRefraction.z, uRefraction.x, uRefraction.y);
    vec2 refractedUV = vUv + refractionMagnitude * refractionAxis;

    vec2 dispersionAxis = dispersionAxisUV(normal, uDirections.zw, uUvMatrix);
    float dispersionMagnitude = bevelDisplacement(depth, uDispersion.z, uDispersion.x, uDispersion.y);
    vec2 dispersionOffset = dispersionMagnitude * dispersionAxis;

    vec4 dispersed = sampleForegroundDispersion(refractedUV, dispersionOffset);
    float alpha = coverage * dispersed.a;
    vec4 premultiplied = vec4(dispersed.rgb * alpha, alpha);

    float edgeSpan = uEdgeFade.y - uEdgeFade.x;
    float edgeRamp = abs(edgeSpan) > kEps
        ? saturate((d - uEdgeFade.x) / edgeSpan)
        : (d >= uEdgeFade.x ? 1.0 : 0.0);
    float edgeMaskOpacity = mix(uEdgeFade.z, uEdgeFade.w, edgeRamp);
    fragColor = (1.0 - edgeMaskOpacity) * premultiplied * uOpacity;
}
"""

    const val SDF_HIGHLIGHT_FRAG_GLSL = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uBackdrop;
uniform vec2 uViewportSize;
uniform vec2 uCenter;
uniform vec2 uHalfSize;
uniform float uCornerRadius;
uniform float uOvalization;
uniform float uHighlightSpread;
uniform float uOpacity;
uniform vec4 uColorRow0;
uniform vec4 uColorRow1;
uniform vec4 uColorRow2;
uniform float uBias;

$COMMON_GLSL
$SDF_ELEMENT_GLSL

const float kSDFEpsilon = 1e-4;

float evaluateHighlightLobe(vec2 gradient, float depth, float width, float height, float cosSpread, vec2 dir, float curvature) {
    if (depth <= -width || height <= 1e-4) {
        return 0.0;
    }
    float t = saturate(depth / height);
    float radial = mix((t < 1.0) ? 1.0 : 0.0, 1.0 - t, curvature);
    float edgeEnvelope =
        saturate(depth / width + 0.5) *
        saturate((height - depth) / width + 0.5);
    float angular = saturate(
        (dot(dir, gradient) - cosSpread) / max(1.0 - cosSpread, kSDFEpsilon)
    );
    return radial * edgeEnvelope * angular;
}

float applyHighlightBias(float lobe, float bias) {
    float denominator = max((1.0 - lobe) * bias + 1.0, kSDFEpsilon);
    return lobe / denominator;
}

void main() {
    vec2 logicalPos = vec2(vUv.x * uViewportSize.x, (1.0 - vUv.y) * uViewportSize.y);
    vec2 sdfPoint = logicalPos - uCenter;
    vec2 blend = continuousCornerBlend(uHalfSize, uCornerRadius);
    vec4 texel = sdfElementTexel(sdfPoint, uHalfSize, uCornerRadius, blend, uOvalization);
    float depth = -texel.x;
    float width = max(fwidth(depth), 1e-4);
    float curvature = 0.75;

    float cosSpread = cos(uHighlightSpread);
    float diffuseCosSpread = cos(uHighlightSpread * 0.65);
    float specBias = 0.0;
    float diffBias = 1.0 / 0.075 - 2.0;

    vec2 keyDir = vec2(0.0, -1.0);
    vec2 fillDir = vec2(0.0, 1.0);
    float keyLobe = evaluateHighlightLobe(texel.yz, depth, width, 1.0, cosSpread, keyDir, curvature);
    float fillLobe = evaluateHighlightLobe(texel.yz, depth, width, 1.0, cosSpread, fillDir, curvature);
    float diffKeyLobe = evaluateHighlightLobe(texel.yz, depth, width, 8.0, diffuseCosSpread, keyDir, 1.0);
    float diffFillLobe = evaluateHighlightLobe(texel.yz, depth, width, 8.0, diffuseCosSpread, fillDir, 1.0);

    float total = keyLobe + fillLobe + diffKeyLobe + diffFillLobe;
    if (total < kSDFEpsilon) {
        discard;
    }

    float coverage =
        applyHighlightBias(keyLobe, specBias) +
        applyHighlightBias(fillLobe, specBias) +
        applyHighlightBias(diffKeyLobe, diffBias) +
        applyHighlightBias(diffFillLobe, diffBias);

    vec4 d = texture(uBackdrop, vUv);
    vec3 straight = d.rgb / max(d.a, 1e-6);
    vec3 mapped = vec3(
        dot(uColorRow0.xyz, straight) + uBias,
        dot(uColorRow1.xyz, straight) + uBias,
        dot(uColorRow2.xyz, straight) + uBias
    );
    mapped = clamp(mapped, vec3(-0.75), vec3(1.0));
    float a = clamp(coverage * uOpacity, 0.0, 1.0);
    fragColor = vec4(mapped * a, a);
}
"""

    const val DISPLACEMENT_WARP_FRAG_GLSL = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uSource;
uniform vec2 uViewportSize;
uniform vec2 uCenter;
uniform vec2 uHalfSize;
uniform float uCornerRadius;
uniform float uOvalization;
uniform float uMapHeight;
uniform float uAmount;
uniform float uOpacity;
uniform int uClipToLens;

$COMMON_GLSL
$SDF_ELEMENT_GLSL

void main() {
    vec2 logicalPos = vec2(vUv.x * uViewportSize.x, (1.0 - vUv.y) * uViewportSize.y);
    vec2 sdfPoint = logicalPos - uCenter;
    vec2 blend = continuousCornerBlend(uHalfSize, uCornerRadius);
    vec4 texel = sdfElementTexel(sdfPoint, uHalfSize, uCornerRadius, blend, uOvalization);
    float depth = -texel.x;
    float width = max(fwidth(depth), 1e-4);
    float coverage = saturate(depth / width + 0.5) * texel.w;

    if (uClipToLens != 0 && coverage <= 0.001) {
        discard;
    }

    float height = max(uMapHeight, 1e-4);
    float t = saturate(depth / height);
    float circularProfile = sqrt(max(0.0, 1.0 - (1.0 - t) * (1.0 - t)));
    float magnitude = circularProfile;
    vec2 disp = texel.yz * (1.0 - magnitude) * saturate((height - depth) / width + 0.5);

    vec2 offsetUv = vec2(disp.x, -disp.y) * (uAmount / uViewportSize);
    vec4 sampled = texture(uSource, clamp(vUv + offsetUv, vec2(0.001), vec2(0.999)));
    if (uClipToLens != 0) {
        fragColor = sampled * coverage * uOpacity;
    } else {
        fragColor = sampled * uOpacity;
    }
}
"""

    const val VIBRANT_CONTENT_FRAG_GLSL = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uBackdrop;
uniform sampler2D uCoverage;
uniform vec4 uColorRow0;
uniform vec4 uColorRow1;
uniform vec4 uColorRow2;
uniform vec4 uColorBias;
uniform float uOpacity;
uniform int uUseCutout;
uniform vec2 uViewportSize;
uniform vec2 uCutoutCenter;
uniform vec2 uCutoutHalfSize;
uniform float uCutoutRadius;
uniform int uInvertCutout;

$COMMON_GLSL
$SDF_ELEMENT_GLSL

void main() {
    float maskAlpha = texture(uCoverage, vUv).a;
    if (maskAlpha <= 0.001) {
        discard;
    }

    float cutout = 1.0;
    if (uUseCutout != 0) {
        vec2 logicalPos = vec2(vUv.x * uViewportSize.x, (1.0 - vUv.y) * uViewportSize.y);
        vec2 p = logicalPos - uCutoutCenter;
        vec2 blend = continuousCornerBlend(uCutoutHalfSize, uCutoutRadius);
        float d = sdfElementTexel(p, uCutoutHalfSize, uCutoutRadius, blend, 0.0).x;
        float fw = max(fwidth(d), 1e-4);
        float inside = saturate(-d / fw + 0.5);
        cutout = (uInvertCutout != 0) ? inside : (1.0 - inside);
    }

    float finalAlpha = maskAlpha * cutout * uOpacity;
    if (finalAlpha <= 0.001) {
        discard;
    }

    vec4 d = texture(uBackdrop, vUv);
    vec4 src = vec4(d.rgb / max(d.a, 1e-6), d.a);
    vec3 mapped = vec3(
        dot(uColorRow0, src) + uColorBias.r,
        dot(uColorRow1, src) + uColorBias.g,
        dot(uColorRow2, src) + uColorBias.b
    );
    mapped = clamp(mapped, vec3(0.0), vec3(1.0));
    fragColor = vec4(mapped * finalAlpha, finalAlpha);
}
"""

    const val RESTING_LENS_FRAG_GLSL = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uSource;
uniform vec2 uViewportSize;
uniform vec2 uCenter;
uniform vec2 uHalfSize;
uniform float uCornerRadius;
uniform float uOpacity;
uniform float uBlurLod;
uniform vec4 uColorRow0;
uniform vec4 uColorRow1;
uniform vec4 uColorRow2;
uniform vec4 uColorBias;

$COMMON_GLSL
$SDF_ELEMENT_GLSL

void main() {
    vec2 logicalPos = vec2(vUv.x * uViewportSize.x, (1.0 - vUv.y) * uViewportSize.y);
    vec2 sdfPoint = logicalPos - uCenter;
    vec2 blend = continuousCornerBlend(uHalfSize, uCornerRadius);
    vec4 field = sdfElementTexel(sdfPoint, uHalfSize, uCornerRadius, blend, 0.0);
    float d = field.x;
    float fw = max(fwidth(d), 1e-4);
    float cov = saturate(-d / fw + 0.5);
    if (cov <= 0.001 || uOpacity <= 0.001) {
        discard;
    }
    vec4 bg = textureLod(uSource, vUv, uBlurLod);
    vec4 src = vec4(bg.rgb / max(bg.a, 1e-6), bg.a);
    vec3 mapped = vec3(
        dot(uColorRow0, src) + uColorBias.r,
        dot(uColorRow1, src) + uColorBias.g,
        dot(uColorRow2, src) + uColorBias.b
    );
    mapped = clamp(mapped, vec3(0.0), vec3(1.0));
    float a = cov * uOpacity;
    fragColor = vec4(mapped * a, a);
}
"""

    const val INNER_SHADOW_FRAG_GLSL = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform vec2 uViewportSize;
uniform vec2 uCenter;
uniform vec2 uHalfSize;
uniform float uCornerRadius;
uniform float uShadowRadius;
uniform float uShadowOffsetY;
uniform float uOpacity;

$COMMON_GLSL
$SDF_ELEMENT_GLSL

void main() {
    if (uOpacity <= 0.001 || uShadowRadius <= 0.001) {
        discard;
    }
    vec2 logicalPos = vec2(vUv.x * uViewportSize.x, (1.0 - vUv.y) * uViewportSize.y);
    vec2 p = logicalPos - uCenter;
    vec2 blend = continuousCornerBlend(uHalfSize, uCornerRadius);
    float d = sdfElementTexel(p, uHalfSize, uCornerRadius, blend, 0.0).x;
    float fw = max(fwidth(d), 1e-4);
    float inside = saturate(-d / fw + 0.5);
    if (inside <= 0.001) {
        discard;
    }
    float shiftedD = sdfElementTexel(p - vec2(0.0, uShadowOffsetY), uHalfSize, uCornerRadius, blend, 0.0).x;
    float shadow = gaussianShadowFalloff(-shiftedD / max(uShadowRadius, 1e-4));
    float a = inside * shadow * uOpacity;
    fragColor = vec4(0.0, 0.0, 0.0, a);
}
"""

    const val BINOMIAL_DOWNSAMPLE_FRAG_GLSL = """#version 300 es
precision highp float;

out vec4 fragColor;

uniform sampler2D uChainInput;
uniform vec2 uTexel;
uniform vec2 uSize;

vec4 combineBinomial3x3(vec4 center, vec4 cardinalSum, vec4 diagonalSum) {
    return center * 0.25 + cardinalSum * 0.125 + diagonalSum * 0.0625;
}

void main() {
    vec2 centerUV = (floor(gl_FragCoord.xy) + 0.5) * uTexel;
    vec2 stepX = vec2(uTexel.x, 0.0);
    vec2 stepY = vec2(0.0, uTexel.y);
    vec4 center = textureLod(uChainInput, centerUV, 0.0);
    vec4 cardinalSum = textureLod(uChainInput, centerUV - stepX, 0.0) +
        textureLod(uChainInput, centerUV + stepX, 0.0) +
        textureLod(uChainInput, centerUV - stepY, 0.0) +
        textureLod(uChainInput, centerUV + stepY, 0.0);
    vec4 diagonalSum = textureLod(uChainInput, centerUV - stepX - stepY, 0.0) +
        textureLod(uChainInput, centerUV - stepX + stepY, 0.0) +
        textureLod(uChainInput, centerUV + stepX - stepY, 0.0) +
        textureLod(uChainInput, centerUV + stepX + stepY, 0.0);
    fragColor = combineBinomial3x3(center, cardinalSum, diagonalSum);
}
"""

    const val FLEX_GLOW_FRAG_GLSL = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uBackdrop;
uniform sampler2D uCoverage;
uniform vec2 uViewportSize;
uniform vec2 uPlatterCenter;
uniform vec2 uPlatterHalfSize;
uniform float uPlatterRadius;
uniform vec4 uColorRow0;
uniform vec4 uColorRow1;
uniform vec4 uColorRow2;
uniform vec4 uColorBias;
uniform float uOpacity;
uniform int uLocalized;
uniform vec2 uGlowCenter;
uniform vec2 uGlowExtent;

$COMMON_GLSL
$SDF_ELEMENT_GLSL

void main() {
    if (uOpacity <= 0.001) {
        discard;
    }
    vec2 logicalPos = vec2(vUv.x * uViewportSize.x, (1.0 - vUv.y) * uViewportSize.y);
    vec2 p = logicalPos - uPlatterCenter;
    vec2 blend = continuousCornerBlend(uPlatterHalfSize, uPlatterRadius);
    float d = sdfElementTexel(p, uPlatterHalfSize, uPlatterRadius, blend, 0.0).x;
    float fw = max(fwidth(d), 1e-4);
    float clip = saturate(-d / fw + 0.5);
    if (clip <= 0.001) {
        discard;
    }

    float maskAlpha = 1.0;
    if (uLocalized != 0) {
        vec2 maskUv = (logicalPos - uGlowCenter) / max(uGlowExtent, vec2(1e-4)) + 0.5;
        if (any(lessThan(maskUv, vec2(0.0))) || any(greaterThan(maskUv, vec2(1.0)))) {
            discard;
        }
        maskAlpha = texture(uCoverage, maskUv).a;
        if (maskAlpha <= 0.001) {
            discard;
        }
    }

    vec4 bg = texture(uBackdrop, vUv);
    vec4 src = vec4(bg.rgb / max(bg.a, 1e-6), bg.a);
    vec3 mapped = vec3(
        dot(uColorRow0, src) + uColorBias.r,
        dot(uColorRow1, src) + uColorBias.g,
        dot(uColorRow2, src) + uColorBias.b
    );
    mapped = clamp(mapped, vec3(-0.75), vec3(1.0));
    float a = saturate(maskAlpha * clip * uOpacity);
    fragColor = vec4(mapped * a, a);
}
"""

    const val WHITE_GLASS_FRAG_GLSL = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uSource;
uniform sampler2D uBackdrop;
uniform vec2 uViewportSize;
uniform float uPixel;
uniform int uCount;
uniform vec4 uRects[$MAX_GLASS_GROUP_PLATTERS];
uniform float uRadii[$MAX_GLASS_GROUP_PLATTERS];
uniform float uSmoothness;
uniform int uFrosted;
uniform float uFrostLod;
uniform float uRimLod;
uniform vec4 uFace;
uniform vec4 uLighting;
uniform vec4 uOptics;
uniform vec4 uShadow;
uniform vec2 uLight;
uniform float uOpacity;

$COMMON_GLSL
$SDF_ELEMENT_GLSL

const int kMaxPlatters = $MAX_GLASS_GROUP_PLATTERS;
const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);
const vec2 LIGHT_AXIS = vec2(0.0, -1.0);
const float BEVEL = 1.2;
const float SHADE_DEPTH = 18.0;
const float SHEEN_DEPTH = 6.0;
const float SHADE = 0.019;
const float HAIRLINE_WIDTH = 0.85;
const float REFLECTION_REACH = 28.0;

float gaussianEdge(float x) {
    float a = abs(x) * 0.70710678;
    float t = 1.0 + a * (0.278393 + a * (0.230389 + a * (0.000972 + a * 0.078108)));
    float t2 = t * t;
    float e = 1.0 - 1.0 / (t2 * t2);
    return 0.5 * (1.0 + sign(x) * e);
}

float coverage(float d) {
    return 1.0 - smoothstep(-0.8 * uPixel, 0.8 * uPixel, d);
}

float coverageFast(float d, float e, float invBand) {
    float t = clamp((d + e) * invBand, 0.0, 1.0);
    return 1.0 - t * t * (3.0 - 2.0 * t);
}

float rimCoverage(float d, float width) {
    float stroke = 0.0;
    float e = 0.8 * uPixel;
    if (d > -e && d < width + e) {
        float invBand = 0.625 / max(uPixel, 1e-4);
        float inner = coverageFast(d - width * 0.173, e, invBand);
        float middle = coverageFast(d - width * 0.5, e, invBand);
        float outer = coverageFast(d - width * 0.827, e, invBand);
        stroke = max((7.0 * (inner + outer) + 16.0 * middle) * (1.0 / 30.0) - coverageFast(d, e, invBand), 0.0);
    }
    return stroke;
}

float lensProfile(float within, float band) {
    float t = clamp(within / max(band, 1e-4), 0.0, 1.0);
    return 1.0 - sqrt(max(0.0, t * (2.0 - t)));
}

vec2 toUv(vec2 logicalPos) {
    return clamp(vec2(logicalPos.x / uViewportSize.x, 1.0 - logicalPos.y / uViewportSize.y), vec2(0.001), vec2(0.999));
}

vec3 sharpAt(vec2 logicalPos) {
    vec4 s = textureLod(uSource, toUv(logicalPos), 0.0);
    return s.rgb / max(s.a, 1e-6);
}

vec3 frostAt(vec2 logicalPos, float lod) {
    vec4 s = textureLod(uBackdrop, toUv(logicalPos), lod);
    return s.rgb / max(s.a, 1e-6);
}

vec4 sampleGroup(vec2 logicalPos, out vec2 centerOut, out vec2 halfOut) {
    vec4 acc = vec4(1e6, 0.0, -1.0, 0.0);
    centerOut = vec2(0.0);
    halfOut = vec2(1.0);
    for (int i = 0; i < kMaxPlatters; ++i) {
        if (i >= uCount) break;
        vec2 c = uRects[i].xy;
        vec2 h = uRects[i].zw;
        float r = uRadii[i];
        vec2 blend = continuousCornerBlend(h, r);
        vec4 e = sdfElementTexel(logicalPos - c, h, r, blend, 0.0);
        if (i == 0) {
            acc = e;
            centerOut = c;
            halfOut = h;
        } else {
            float s = uSmoothness > 1e-3 ? clamp(0.5 + 0.5 * (e.x - acc.x) / uSmoothness, 0.0, 1.0) : (acc.x <= e.x ? 1.0 : 0.0);
            centerOut = mix(c, centerOut, s);
            halfOut = mix(h, halfOut, s);
            acc = sdfUnion(e, acc, uSmoothness);
        }
    }
    return acc;
}

vec3 faceTone(vec3 seen) {
    if (uFrosted == 0) return seen;
    float l = dot(seen, LUMA);
    float tl = uFace.x + l * (uFace.y - uFace.z * l);
    float chroma = max(max(seen.r, seen.g), seen.b) - min(min(seen.r, seen.g), seen.b);
    float sat = uFace.w * (1.0 - 0.38 * smoothstep(0.12, 0.72, chroma));
    return clamp(vec3(tl) + (seen - vec3(l)) * sat, 0.0, 1.0);
}

vec3 finishLighting(vec3 seen, vec2 n, float d) {
    if (d > -SHADE_DEPTH) {
        float within = max(-d, 0.0);
        float facing = dot(n, uLight);
        float alignment = abs(facing);
        float flank = 1.0 - alignment;
        float bump = within < 7.0 ? smoothstep(0.0, 7.0, within) : (1.0 - smoothstep(7.0, SHADE_DEPTH, within));
        float flankBand = within < 5.0 ? 1.0 : (within >= 17.0 ? 0.0 : 1.0 - smoothstep(5.0, 17.0, within));
        seen *= 1.0 - (SHADE * max(facing, 0.0) * bump + SHADE * flank * flankBand);

        float rawBevel = rimCoverage(-d, 0.85 * BEVEL);
        if (within < SHEEN_DEPTH || rawBevel > 0.0) {
            float shine = alignment * alignment * alignment;
            if (within < SHEEN_DEPTH) {
                float sheen = uLighting.y * shine * (1.0 - within * (1.0 / SHEEN_DEPTH));
                seen += (1.0 - seen) * sheen;
            }
            if (rawBevel > 0.0) {
                float bevel = rawBevel / max(coverage(d), 1e-4);
                seen = min(seen + uLighting.x * shine * bevel, vec3(1.0));
            }
        }
    }
    return seen;
}

float outerHairline(vec2 logicalPos, vec2 n, float d) {
    float dark = 0.0;
    if (uLighting.z > 0.0) {
        float band = rimCoverage(d, HAIRLINE_WIDTH);
        if (band > 0.0) {
            float flank = 1.0 - abs(dot(n, LIGHT_AXIS));
            float strength = uLighting.z * mix(uLighting.w, 1.0, flank);
            float luma = dot(sharpAt(logicalPos), LUMA);
            dark = band * min(strength / max(luma, 0.35), 0.9);
        }
    }
    return dark;
}

vec3 ambientRim(vec3 lit, vec2 logicalPos, float d, vec2 n, vec2 center, vec2 halfSize, float wash) {
    vec2 edge = logicalPos - d * n;
    vec2 ray = n * REFLECTION_REACH;
    vec3 far = uFrosted == 1 ? frostAt(edge + ray, uRimLod) : sharpAt(edge + ray);
    vec3 nearby = uFrosted == 1
        ? max(
            0.42 * frostAt(edge + ray * 0.33, uRimLod)
            + 0.34 * frostAt(edge + ray * 0.66, uRimLod)
            + 0.24 * far,
            0.62 * far
        )
        : 0.35 * sharpAt(edge + ray * 0.33) + 0.35 * sharpAt(edge + ray * 0.66) + 0.30 * far;
    float chroma = max(nearby.r, max(nearby.g, nearby.b)) - min(nearby.r, min(nearby.g, nearby.b));
    if (chroma <= 0.008) return lit;

    vec3 local = uFrosted == 1 ? frostAt(edge, uRimLod) : sharpAt(edge);
    vec3 delta = max(nearby - local, vec3(0.0));
    float peak = max(delta.r, max(delta.g, delta.b));
    if (peak <= 0.0) return lit;

    float gain = uFrosted == 1 ? inversesqrt(0.05 + peak) : 0.55;
    vec3 spill = delta * (gain * smoothstep(0.008, 0.075, chroma));
    float weight = 0.30 * wash * wash;
    float rawBevel = rimCoverage(-d, BEVEL);
    if (rawBevel > 0.0) {
        float bevel = rawBevel / max(coverage(d), 1e-4);
        vec2 offset = (edge - center) / max(halfSize, vec2(1.0));
        float lateral = dot(offset, vec2(-n.y, n.x));
        float glint = 1.0 - smoothstep(0.0, 0.75, abs(lateral));
        weight += (0.66 + 0.20 * glint) * bevel;
    }
    return lit + (1.0 - lit) * spill * weight;
}

void main() {
    if (uCount <= 0 || uOpacity <= 0.001) discard;
    vec2 logicalPos = vec2(vUv.x * uViewportSize.x, (1.0 - vUv.y) * uViewportSize.y);
    vec2 center, halfSize;
    vec4 elem = sampleGroup(logicalPos, center, halfSize);
    float d = elem.x;
    vec2 n = elem.yz;
    float cover = coverage(d) * elem.w;
    float dark = outerHairline(logicalPos, n, d) * elem.w;

    if (uShadow.w > 0.0 && cover < 1.0) {
        vec2 sc, sh;
        float sd = sampleGroup(logicalPos - uShadow.xy, sc, sh).x;
        float shade = 1.0 - gaussianEdge(sd / max(uShadow.z, 1e-4));
        dark += (1.0 - cover - dark) * uShadow.w * shade * elem.w;
    }

    if (cover <= 0.001 && dark <= 0.001) discard;

    vec3 body = vec3(0.0);
    if (cover > 0.001) {
        float within = max(-d, 0.0);
        float halfMin = max(min(halfSize.x, halfSize.y), 1.0);
        float band = clamp(uOptics.x, 1.0, halfMin);
        float pull = within < band ? halfMin * uOptics.y * lensProfile(within, band) : 0.0;
        vec2 at = logicalPos - n * pull;
        vec3 seen = uFrosted == 1 ? frostAt(at, uFrostLod) : sharpAt(at);
        seen = faceTone(seen);

        if (uFrosted == 1 && within < 1.0 && uOptics.w > 0.0) {
            float outer = max(16.0, halfMin * 0.5) * lensProfile(within, max(16.0, halfMin * 0.4));
            seen = mix(seen, frostAt(logicalPos + n * outer, uFrostLod), uOptics.w * (1.0 - within));
        }

        vec3 lit = finishLighting(seen, n, d);
        float rimDepth = min(uFrosted == 1 ? 12.0 : 5.0, 0.6 * halfMin);
        if (within < rimDepth) {
            lit = ambientRim(lit, logicalPos, d, n, center, halfSize, 1.0 - within / rimDepth);
        }
        body = lit;
    }

    fragColor = vec4(body * cover, cover + dark) * uOpacity;
}
"""

    private const val GROUP_FIELD_HELPER_GLSL = """
const int kMaxPlatters = $MAX_GLASS_GROUP_PLATTERS;
uniform int uCount;
uniform vec4 uRects[$MAX_GLASS_GROUP_PLATTERS];
uniform float uRadii[$MAX_GLASS_GROUP_PLATTERS];
uniform float uSmoothness;

vec4 sampleGroupField(vec2 logicalPos, vec2 offset, float ovalization) {
    vec4 acc = vec4(1e6, 0.0, 1.0, 0.0);
    for (int i = 0; i < kMaxPlatters; ++i) {
        if (i >= uCount) break;
        vec2 center = uRects[i].xy;
        vec2 halfSize = uRects[i].zw;
        float radius = uRadii[i];
        vec2 blend = continuousCornerBlend(halfSize, radius);
        vec4 elem = sdfElementTexel(logicalPos - center + offset, halfSize, radius, blend, ovalization);
        acc = sdfUnion(elem, acc, uSmoothness);
    }
    return acc;
}
"""

    const val GLASS_GROUP_BG_FRAG_GLSL = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uSource;
uniform vec2 uViewportSize;
uniform float uOvalization;
uniform float uOpacity;

uniform vec4 uUvMatrix;
uniform vec4 uRefraction;
uniform vec4 uOuterAndBlur;
uniform vec4 uBlurDistances;
uniform vec4 uBlurWidths;
uniform vec4 uBlurFill;
uniform vec4 uFaceMatrix0;
uniform vec4 uFaceMatrix1;
uniform vec4 uFaceMatrix2;
uniform vec4 uFaceAndClamp;
uniform vec4 uBleedMatrix0;
uniform vec4 uBleedMatrix1;
uniform vec4 uBleedMatrix2;
uniform vec4 uBleedParams;
uniform vec4 uBleedBand;
uniform vec4 uDispersion;
uniform vec4 uDirections;
uniform vec4 uRimGeometry;
uniform vec4 uRimStyle;
uniform vec4 uRingGeometry;
uniform vec4 uRingStyle;
uniform vec4 uShadowGeometry;
uniform vec4 uShadowBackdrop;
uniform vec4 uShadowMatrix0;
uniform vec4 uShadowMatrix1;
uniform vec4 uShadowMatrix2;
uniform vec4 uShadowBlend;
uniform vec4 uToneHold;
uniform int uFlags;

$COMMON_GLSL
$SDF_ELEMENT_GLSL
$GROUP_FIELD_HELPER_GLSL

const int kGlassFlagRefraction   = 1 << 0;
const int kGlassFlagBlurFill     = 1 << 1;
const int kGlassFlagBleed        = 1 << 2;
const int kGlassFlagRimHighlight = 1 << 3;
const int kGlassFlagRingShadow   = 1 << 4;
const int kGlassFlagDropShadow   = 1 << 5;
const float kEps = 1e-6;
const float kWidthFloor = 1e-4;
const vec3 kRec709Luma = vec3(0.2126, 0.7152, 0.0722);

vec2 projectNormalToUV(vec2 normal, vec4 uvMatrix) {
    return vec2(dot(uvMatrix.xy, normal), -dot(uvMatrix.zw, normal));
}

float bevelDisplacement(float depth, float offset, float amount, float height) {
    if (amount == 0.0) return 0.0;
    float effectiveDepth = depth - offset;
    if (height <= 0.0) return effectiveDepth <= 0.0 ? amount : 0.0;
    float u = saturate(effectiveDepth / height);
    return amount * (1.0 - sqrt(max(0.0, u * (2.0 - u))));
}

float hermiteRamp(float value, float start, float end) {
    float span = end - start;
    if (abs(span) <= kEps) return (value >= start) ? 1.0 : 0.0;
    float t = saturate((value - start) / span);
    return t * t * (3.0 - 2.0 * t);
}

float blurSigmaToLod(float sigma) {
    if (sigma <= 0.0) return 0.0;
    return 0.5 * log2(max(1.0, 1.0 + (12.0 / 11.0) * sigma * sigma));
}

float evaluateLayeredBlurSigma(float value, vec4 distances, vec4 widths, float baseSigma) {
    float w = widths.x;
    w = mix(w, widths.y, hermiteRamp(value, distances.x, distances.y));
    w = mix(w, widths.z, hermiteRamp(value, distances.y, distances.z));
    w = mix(w, widths.w, hermiteRamp(value, distances.z, distances.w));
    return baseSigma * w;
}

vec3 unpremultiplySafe(vec4 color) {
    return color.rgb / max(color.a, kEps);
}

vec3 applyColorMatrix3x4(vec3 rgb, vec4 row0, vec4 row1, vec4 row2) {
    return vec3(
        dot(row0.xyz, rgb) + row0.w,
        dot(row1.xyz, rgb) + row1.w,
        dot(row2.xyz, rgb) + row2.w
    );
}

vec3 applyLuminanceCeiling(vec3 rgb, float maxLuma) {
    if (maxLuma >= 0.9999) return rgb;
    float luma = max(dot(rgb, kRec709Luma), 0.0);
    float scale = maxLuma / max(maxLuma + (1.0 - maxLuma) * luma, kEps);
    return rgb * scale;
}

vec3 applyFaceTransfer(vec3 rgb) {
    vec3 rolled = applyLuminanceCeiling(rgb, uFaceAndClamp.y);
    return applyColorMatrix3x4(rolled, uFaceMatrix0, uFaceMatrix1, uFaceMatrix2);
}

vec4 sampleBackdrop(vec2 uv, float lod) {
    return textureLod(uSource, clamp(uv, vec2(0.001), vec2(0.999)), lod);
}

void main() {
    if (uCount <= 0 || uOpacity <= 0.001) discard;
    vec2 logicalPos = vec2(vUv.x * uViewportSize.x, (1.0 - vUv.y) * uViewportSize.y);
    vec4 element = sampleGroupField(logicalPos, vec2(0.0), uOvalization);
    float d = element.x;
    float fw = max(fwidth(d), kWidthFloor);
    float cov = element.w * saturate(-d / fw + 0.5);
    vec2 normal = element.yz;
    vec2 uvAxis = projectNormalToUV(normal, uUvMatrix);

    bool hasRefraction = (uFlags & kGlassFlagRefraction) != 0;
    bool hasBlurFill   = (uFlags & kGlassFlagBlurFill) != 0;
    bool hasBleed      = (uFlags & kGlassFlagBleed) != 0;
    bool hasRim        = (uFlags & kGlassFlagRimHighlight) != 0;
    bool hasRing       = (uFlags & kGlassFlagRingShadow) != 0;
    bool hasShadow     = (uFlags & kGlassFlagDropShadow) != 0;

    vec2 shadowField = vec2(0.0);
    if (hasShadow && cov < 1.0) {
        shadowField = sampleGroupField(logicalPos, uShadowGeometry.xy, uOvalization).xw;
    }
    vec2 ringField = vec2(0.0);
    if (hasRing && (cov > 0.0 || uRingStyle.y < 1.0)) {
        ringField = sampleGroupField(logicalPos, uRingGeometry.xy, uOvalization).xw;
    }

    float highlight = 0.0;
    if (hasRim) {
        float height = uRimGeometry.x;
        float amount = uRimGeometry.w;
        if (height > 0.0 && amount > 0.0 && element.w > 0.0) {
            float offset = uRimGeometry.y;
            float shifted = offset + d;
            float rDepth = -shifted;
            float halfWidth = fw * 0.5;
            bool exteriorStroke = (offset < 0.0) && (abs(height + offset) < 1e-3);
            if (shifted < halfWidth && (exteriorStroke ? (cov < 1.0) : (rDepth < height + halfWidth))) {
                float invWidth = 1.0 / fw;
                float outerEdge = saturate(rDepth * invWidth + 0.5);
                float innerEdge = 1.0 - cov;
                float radial = 1.0;
                if (!exteriorStroke) {
                    innerEdge = saturate((height - rDepth) * invWidth + 0.5);
                    float t = 1.0 - saturate(rDepth / height);
                    radial = t * t * (3.0 - 2.0 * t);
                }
                float envelope = radial * element.w * innerEdge * outerEdge;
                float cosSpread = uRimGeometry.z;
                float alignment = abs(dot(uDirections.zw, normal));
                float lobe = saturate((alignment - cosSpread) / max(1.0 - cosSpread, kEps));
                highlight = envelope * pow(lobe, 1.0 + amount);
            }
        }
    }

    float ring = 0.0;
    if (hasRing) {
        float ringSpan = saturate(1.0 - max(-ringField.x, 0.0) / max(uRingGeometry.z, kEps));
        float ringFall = gaussianShadowFalloff(ringField.x / uRingGeometry.w);
        float ringMask = mix(1.0, cov, uRingStyle.y);
        ring = ringSpan * ringFall * ringMask * uRingStyle.x;
    }

    vec4 shadow = vec4(0.0);
    float shadowCov = 0.0;
    if (hasShadow && cov < 1.0) {
        float falloff = gaussianShadowFalloff(shadowField.x / uShadowGeometry.z);
        shadowCov = falloff * uShadowGeometry.w * (1.0 - cov) * shadowField.y;
        shadow = vec4(0.0, 0.0, 0.0, shadowCov);
    }

    if (cov <= 0.0 && shadowCov < kEps && highlight < kEps && ring < kEps) discard;

    vec4 face = vec4(0.0);
    if (cov > 0.0) {
        float depth = -d;
        float baseSigma = uOuterAndBlur.w;
        vec4 primarySample;
        if (hasRefraction) {
            float innerShift = bevelDisplacement(depth, 0.0, uRefraction.x, uRefraction.y);
            float sigma = evaluateLayeredBlurSigma(d + innerShift, uBlurDistances, uBlurWidths, baseSigma);
            primarySample = sampleBackdrop(vUv + innerShift * uvAxis, blurSigmaToLod(sigma));
        } else {
            primarySample = sampleBackdrop(vUv, blurSigmaToLod(baseSigma * uBlurWidths.x));
        }
        face = vec4(unpremultiplySafe(primarySample), 1.0);

        if (hasBlurFill) {
            vec3 fillRGB = unpremultiplySafe(sampleBackdrop(vUv, blurSigmaToLod(uBlurFill.x)));
            float darken = uBlurFill.y;
            float lighten = uBlurFill.z;
            vec3 blended = lighten * max(face.rgb, fillRGB) + darken * min(face.rgb, fillRGB) + (1.0 - darken - lighten) * face.rgb;
            face = vec4(mix(blended, fillRGB, uBlurFill.w), 1.0);
        }

        if (hasRefraction && uOuterAndBlur.z > 0.0) {
            float mixFactor = hermiteRamp(d, uOuterAndBlur.x, uOuterAndBlur.y);
            if (mixFactor > 0.0) {
                float outerShift = bevelDisplacement(depth, 0.0, uRefraction.z, uRefraction.w);
                float outerSigma = evaluateLayeredBlurSigma(d + outerShift, uBlurDistances, uBlurWidths, baseSigma);
                vec4 outerSample = sampleBackdrop(vUv + outerShift * uvAxis, blurSigmaToLod(outerSigma));
                face = mix(face, vec4(unpremultiplySafe(outerSample), outerSample.a), uOuterAndBlur.z * mixFactor);
            }
        }

        float faceOpacity = uFaceAndClamp.x;
        if (faceOpacity > 0.0) {
            face = vec4(mix(face.rgb, applyFaceTransfer(face.rgb), faceOpacity), face.a);
        }

        if (hasBleed) {
            float band = hermiteRamp(d, uBleedBand.x, uBleedBand.y);
            if (band > 0.0) {
                float bleedShift = bevelDisplacement(depth, 0.0, uBleedParams.x, uBleedParams.y);
                vec3 bleedSrc = unpremultiplySafe(sampleBackdrop(vUv + bleedShift * uvAxis, blurSigmaToLod(uBleedParams.z)));
                vec3 bleedRGB = applyColorMatrix3x4(bleedSrc, uBleedMatrix0, uBleedMatrix1, uBleedMatrix2);
                float luma = saturate(dot(face.rgb, kRec709Luma));
                float tone = uBleedBand.z > 0.5 ? luma : (1.0 - luma);
                face = vec4(mix(face.rgb, bleedRGB, band * (tone * tone * tone) * uBleedParams.w), face.a);
            }
        }
    }

    vec4 composited = mix(shadow, face, cov);
    if (hasRing && ring > 0.0) {
        composited = composited * (1.0 - ring) + vec4(0.0, 0.0, 0.0, ring);
    }
    if (hasRim && highlight > kEps) {
        vec3 rgb = composited.rgb;
        vec3 backdrop = vec3(0.0);
        if (composited.a < 1.0) {
            backdrop = unpremultiplySafe(sampleBackdrop(vUv, 0.0));
            vec3 exterior = backdrop;
            float rimFaceOpacity = uFaceAndClamp.x;
            if (rimFaceOpacity > 0.0) {
                exterior = mix(backdrop, applyFaceTransfer(backdrop), rimFaceOpacity * highlight);
            }
            rgb = exterior * (1.0 - composited.a) + composited.rgb;
        }
        float bias = uRimStyle.x * highlight;
        vec3 lit = bias < 0.0 ? (rgb * exp(2.0 * bias)) : (vec3(1.0) - (vec3(1.0) - rgb) * exp(-2.0 * bias));
        float litAlpha = composited.a + (1.0 - composited.a) * (uRimStyle.y * highlight);
        composited = vec4(lit - (1.0 - litAlpha) * backdrop, litAlpha);
    }
    fragColor = composited * uOpacity;
}
"""

    const val GLASS_GROUP_HIGHLIGHT_FRAG_GLSL = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uBackdrop;
uniform vec2 uViewportSize;
uniform float uOvalization;
uniform float uHighlightSpread;
uniform float uOpacity;
uniform vec4 uColorRow0;
uniform vec4 uColorRow1;
uniform vec4 uColorRow2;
uniform float uBias;

$COMMON_GLSL
$SDF_ELEMENT_GLSL
$GROUP_FIELD_HELPER_GLSL

const float kSDFEpsilon = 1e-4;

float evaluateHighlightLobe(vec2 gradient, float depth, float width, float height, float cosSpread, vec2 dir, float curvature) {
    if (depth <= -width || height <= 1e-4) return 0.0;
    float t = saturate(depth / height);
    float radial = mix((t < 1.0) ? 1.0 : 0.0, 1.0 - t, curvature);
    float edgeEnvelope =
        saturate(depth / width + 0.5) *
        saturate((height - depth) / width + 0.5);
    float angular = saturate(
        (dot(dir, gradient) - cosSpread) / max(1.0 - cosSpread, kSDFEpsilon)
    );
    return radial * edgeEnvelope * angular;
}

float applyHighlightBias(float lobe, float bias) {
    float denominator = max((1.0 - lobe) * bias + 1.0, kSDFEpsilon);
    return lobe / denominator;
}

void main() {
    if (uCount <= 0 || uOpacity <= 0.001) discard;
    vec2 logicalPos = vec2(vUv.x * uViewportSize.x, (1.0 - vUv.y) * uViewportSize.y);
    vec4 elem = sampleGroupField(logicalPos, vec2(0.0), uOvalization);
    float depth = -elem.x;
    float width = max(fwidth(depth), 1e-4);
    float curvature = 0.75;

    float cosSpread = cos(uHighlightSpread);
    float diffuseCosSpread = cos(uHighlightSpread * 0.65);
    float specBias = 0.0;
    float diffBias = 1.0 / 0.075 - 2.0;

    vec2 keyDir = vec2(0.0, -1.0);
    vec2 fillDir = vec2(0.0, 1.0);
    float keyLobe = evaluateHighlightLobe(elem.yz, depth, width, 1.0, cosSpread, keyDir, curvature);
    float fillLobe = evaluateHighlightLobe(elem.yz, depth, width, 1.0, cosSpread, fillDir, curvature);
    float diffKeyLobe = evaluateHighlightLobe(elem.yz, depth, width, 8.0, diffuseCosSpread, keyDir, 1.0);
    float diffFillLobe = evaluateHighlightLobe(elem.yz, depth, width, 8.0, diffuseCosSpread, fillDir, 1.0);

    float total = keyLobe + fillLobe + diffKeyLobe + diffFillLobe;
    if (total < kSDFEpsilon) discard;

    float coverage =
        applyHighlightBias(keyLobe, specBias) +
        applyHighlightBias(fillLobe, specBias) +
        applyHighlightBias(diffKeyLobe, diffBias) +
        applyHighlightBias(diffFillLobe, diffBias);

    vec4 bg = texture(uBackdrop, vUv);
    vec3 src = bg.rgb / max(bg.a, 1e-6);
    vec3 mapped = vec3(
        dot(uColorRow0.xyz, src) + uBias,
        dot(uColorRow1.xyz, src) + uBias,
        dot(uColorRow2.xyz, src) + uBias
    );
    mapped = clamp(mapped, vec3(-0.75), vec3(1.0));
    float a = clamp(coverage * uOpacity, 0.0, 1.0);
    fragColor = vec4(mapped * a, a);
}
"""

    const val SOLID_CAPSULE_FRAG_GLSL = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform vec2 uViewportSize;
uniform vec2 uCenter;
uniform vec2 uHalfSize;
uniform float uCornerRadius;
uniform vec4 uColor;
uniform float uOpacity;
uniform int uUseClip;
uniform vec2 uClipCenter;
uniform vec2 uClipHalfSize;
uniform float uClipRadius;
uniform int uShadowOnly;
uniform vec2 uShadowOffset;
uniform float uShadowRadius;

$COMMON_GLSL
$SDF_ELEMENT_GLSL

void main() {
    if (uOpacity <= 0.001 || uColor.a <= 0.001) discard;
    vec2 logicalPos = vec2(vUv.x * uViewportSize.x, (1.0 - vUv.y) * uViewportSize.y);

    float clip = 1.0;
    if (uUseClip != 0) {
        vec2 cp = logicalPos - uClipCenter;
        vec2 cBlend = continuousCornerBlend(uClipHalfSize, uClipRadius);
        float cd = sdfElementTexel(cp, uClipHalfSize, uClipRadius, cBlend, 0.0).x;
        float cfw = max(fwidth(cd), 1e-4);
        clip = saturate(-cd / cfw + 0.5);
        if (clip <= 0.001) discard;
    }

    vec2 p = logicalPos - uCenter;
    vec2 blend = continuousCornerBlend(uHalfSize, uCornerRadius);
    float d = sdfElementTexel(p, uHalfSize, uCornerRadius, blend, 0.0).x;
    float fw = max(fwidth(d), 1e-4);
    float inside = saturate(-d / fw + 0.5);

    float cov;
    if (uShadowOnly != 0) {
        float sd = sdfElementTexel(p - uShadowOffset, uHalfSize, uCornerRadius, blend, 0.0).x;
        float falloff = gaussianShadowFalloff(sd / max(uShadowRadius, 1e-4));
        cov = (1.0 - inside) * falloff;
    } else {
        cov = inside;
    }

    float a = saturate(cov * clip * uColor.a * uOpacity);
    if (a <= 0.001) discard;
    fragColor = vec4(uColor.rgb * a, a);
}
"""

    const val BLUR_CAPSULE_FRAG_GLSL = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uSource;
uniform vec2 uViewportSize;
uniform vec2 uCenter;
uniform vec2 uHalfSize;
uniform float uCornerRadius;
uniform float uBlurLod;
uniform float uOpacity;

$COMMON_GLSL
$SDF_ELEMENT_GLSL

void main() {
    if (uOpacity <= 0.001) discard;
    vec2 logicalPos = vec2(vUv.x * uViewportSize.x, (1.0 - vUv.y) * uViewportSize.y);
    vec2 p = logicalPos - uCenter;
    vec2 blend = continuousCornerBlend(uHalfSize, uCornerRadius);
    float d = sdfElementTexel(p, uHalfSize, uCornerRadius, blend, 0.0).x;
    float fw = max(fwidth(d), 1e-4);
    float cov = saturate(-d / fw + 0.5);
    if (cov <= 0.001) discard;
    vec4 s = textureLod(uSource, vUv, uBlurLod);
    fragColor = s * (cov * uOpacity);
}
"""

    const val WELL_TRACK_GRADIENT_FRAG_GLSL = """#version 300 es
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uTrackTex;
uniform vec2 uViewportSize;
uniform vec2 uWellCenter;
uniform vec2 uWellHalfSize;
uniform float uWellRadius;
uniform float uImageLeft;
uniform float uImageWidth;
uniform vec4 uOnTint;
uniform float uOpacity;
uniform int uFlipX;

$COMMON_GLSL
$SDF_ELEMENT_GLSL

void main() {
    vec2 logicalPos = vec2(vUv.x * uViewportSize.x, (1.0 - vUv.y) * uViewportSize.y);
    vec2 p = logicalPos - uWellCenter;
    vec2 blend = continuousCornerBlend(uWellHalfSize, uWellRadius);
    float d = sdfElementTexel(p, uWellHalfSize, uWellRadius, blend, 0.0).x;
    float fw = max(fwidth(d), 1e-4);
    float clip = saturate(-d / fw + 0.5);
    if (clip <= 0.001) discard;
    float u = (logicalPos.x - uImageLeft) / max(uImageWidth, 1e-4);
    if (uFlipX != 0) u = 1.0 - u;
    float texA = texture(uTrackTex, vec2(clamp(u, 0.0, 1.0), 0.5)).a;
    float a = saturate(texA * clip * uOnTint.a * uOpacity);
    if (a <= 0.001) discard;
    fragColor = vec4(uOnTint.rgb * a, a);
}
"""
}
