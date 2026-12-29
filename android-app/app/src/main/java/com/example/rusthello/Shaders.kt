package com.example.rusthello

/**
 * OpenGL ES 3.00 shader sources for the RustCore GP renderer.
 *
 * Pipeline overview:
 *  - PBR pass: dual-lobe metallic/diffuse + automotive clearcoat, prefiltered HDR
 *    cubemap IBL, PCSS contact-hardening sun shadows, planar track reflections,
 *    Rayleigh/Mie aerial perspective and analytical car ground-bounce occlusion.
 *  - Sky pass: Rayleigh/Mie atmospheric scattering, forward-scattered solar halo,
 *    crepuscular shafts near a low sun and a linear HDR sun disc for bloom.
 *  - Post pass: HDR bright extraction, separable Gaussian bloom pyramid, additive
 *    composite, grazing vignette, micro-dither and ACES Filmic + sRGB output.
 */
internal object Shaders {

    // ------------------------------------------------------------------
    // Main scene PBR (also reused for the half-res planar reflection pass)
    // ------------------------------------------------------------------
    val pbrVert = """#version 300 es
precision highp float;
precision highp int;
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNormal;
layout(location=2) in vec2 aUv;
uniform mat4 uModel;
uniform mat4 uViewProj;
uniform mat4 uLightSpace;
out vec3 vWorldPos;
out vec3 vNormal;
out vec2 vUv;
out vec4 vShadow;
void main() {
    vec4 wp = uModel * vec4(aPos, 1.0);
    mat3 nm = mat3(uModel[0].xyz, uModel[1].xyz, uModel[2].xyz);
    vWorldPos = wp.xyz;
    vNormal = normalize(nm * aNormal);
    vUv = aUv;
    vShadow = uLightSpace * wp;
    gl_Position = uViewProj * wp;
}
"""

    val pbrFrag = """#version 300 es
precision highp float;
precision highp int;

in vec3 vWorldPos;
in vec3 vNormal;
in vec2 vUv;
in vec4 vShadow;

uniform sampler2D uAlbedoTex;
uniform sampler2D uNormalTex;
uniform sampler2D uRoughTex;
uniform sampler2D uWetMaskTex;
uniform sampler2D uShadowMap;
uniform sampler2D uReflectionTex;
uniform samplerCube uEnvMap;
uniform int uTexMode; // 0 none, 1 full PBR texture set, 2 albedo only
uniform vec3 uBaseColor;
uniform float uMetallic;
uniform float uRoughness;
uniform vec3 uEmissive;
uniform vec3 uCamPos;
uniform vec3 uSunDir;
uniform vec3 uSunColor;
uniform vec3 uAmbient;
uniform float uWetness;
uniform float uRain;
uniform float uFogDensity;
uniform vec3 uFogColor;
uniform vec4 uLights[8];
uniform vec3 uLightColor[8];
uniform int uNumLights;
uniform float uNight;
uniform float uHeadlight;
uniform vec3 uPlayerPos;
uniform vec3 uPlayerFwd;
uniform float uAlpha;
uniform float uShadowStrength;
uniform float uKeel;
uniform float uEnvMaxLod;
uniform vec3 uEnvTint;
uniform float uClearcoat;
uniform float uClearcoatRough;
uniform float uCarMode;
uniform vec3 uCarOrigin;
uniform vec3 uCarRight;
uniform vec3 uCarFwd;
uniform float uCarWheelX;
uniform float uCarWheelZ;
uniform float uHasReflection;
uniform mat4 uReflectionVP;
uniform int uRoadSurface;
uniform float uTrackHalfWidth;
uniform float uClipEnable;
uniform vec4 uClipPlane;

out vec4 fragColor;

const float PI = 3.14159265359;
const float SHADOW_TEXELS = 2048.0;

const vec2 POISSON_8[8] = vec2[8](
    vec2(-0.613, 0.617), vec2(0.170, -0.040), vec2(-0.299, 0.791),
    vec2(0.645, -0.512), vec2(-0.818, -0.289), vec2(0.328, 0.443),
    vec2(0.308, 0.867), vec2(-0.202, -0.735)
);

const vec2 POISSON_12[12] = vec2[12](
    vec2(-0.326, -0.406), vec2(-0.840, -0.074), vec2(-0.696, 0.457),
    vec2(-0.203, 0.621), vec2(0.962, -0.195), vec2(0.473, -0.480),
    vec2(0.519, 0.767), vec2(0.185, -0.893), vec2(0.507, 0.064),
    vec2(0.896, 0.412), vec2(-0.322, -0.933), vec2(-0.792, -0.598)
);

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

// ------------------------------------------------------------------
// Contact-hardening PCSS soft shadows (8-tap blocker + 12-tap PCF)
// ------------------------------------------------------------------
float shadowPCSS(vec4 sc, float NdotL) {
    vec3 p = sc.xyz / max(sc.w, 1e-5);
    p = p * 0.5 + 0.5;
    if (p.x < 0.002 || p.x > 0.998 || p.y < 0.002 || p.y > 0.998 || p.z < 0.0 || p.z > 1.0) return 1.0;

    float bias = 0.00045 + 0.0018 * (1.0 - clamp(NdotL, 0.0, 1.0));
    float rot = hash12(gl_FragCoord.xy) * 6.2831853;
    float cs = cos(rot);
    float sn = sin(rot);
    mat2 R = mat2(cs, -sn, sn, cs);

    // Blocker search: estimate average blocker depth in a wide kernel.
    float searchRadius = 22.0 / SHADOW_TEXELS;
    float blockerSum = 0.0;
    float blockers = 0.0;
    for (int i = 0; i < 8; i++) {
        vec2 o = R * POISSON_8[i] * searchRadius;
        float d = texture(uShadowMap, p.xy + o).r;
        if (d < p.z - bias) {
            blockerSum += d;
            blockers += 1.0;
        }
    }
    if (blockers < 0.5) return 1.0;

    // Penumbra size grows with receiver-to-blocker separation (contact hardening).
    float avgBlocker = blockerSum / blockers;
    float distDiff = max(p.z - bias - avgBlocker, 0.0);
    float radiusTexels = clamp(1.55 + distDiff * 265.0, 1.55, 27.0);
    float radius = radiusTexels / SHADOW_TEXELS;

    float acc = 0.0;
    for (int i = 0; i < 12; i++) {
        vec2 o = R * POISSON_12[i] * radius;
        float d = texture(uShadowMap, p.xy + o).r;
        acc += (p.z - bias <= d) ? 1.0 : 0.0;
    }
    return acc / 12.0;
}

// ------------------------------------------------------------------
// PBR helpers: GGX + correlated Smith + analytic split-sum BRDF
// ------------------------------------------------------------------
float D_GGX(float NoH, float alpha) {
    float a2 = alpha * alpha;
    float d = NoH * NoH * (a2 - 1.0) + 1.0;
    return a2 / (PI * d * d + 1e-6);
}

float V_SmithGGXCorrelated(float NoV, float NoL, float alpha) {
    float a2 = alpha * alpha;
    float gv = NoL * sqrt(NoV * NoV * (1.0 - a2) + a2);
    float gl = NoV * sqrt(NoL * NoL * (1.0 - a2) + a2);
    return 0.5 / max(gv + gl, 1e-5);
}

vec3 fresnelSchlick(float VoH, vec3 F0) {
    return F0 + (1.0 - F0) * pow(clamp(1.0 - VoH, 0.0, 1.0), 5.0);
}

// Karis mobile fit of the split-sum environment BRDF LUT.
vec2 envBRDFApprox(float rough, float NoV) {
    const vec4 c0 = vec4(-1.0, -0.0275, -0.572, 0.022);
    const vec4 c1 = vec4(1.0, 0.0425, 1.04, -0.04);
    vec4 r = rough * c0 + c1;
    float a004 = min(r.x * r.x, exp2(-9.28 * NoV)) * r.x + r.y;
    return vec2(-1.04, 1.04) * a004 + r.zw;
}

// Multi-bounce energy compensation (Fdez-Aguera style GGX residual).
vec3 multiScatterFresnel(vec3 F0, vec2 brdf) {
    vec3 Favg = F0 + (1.0 - F0) / 21.0;
    vec3 FssEss = F0 * brdf.x + brdf.y;
    float Ess = clamp(brdf.x + brdf.y, 0.0, 1.0);
    float Ems = max(1.0 - Ess, 0.0);
    vec3 denom = max(vec3(1.0) - Ems * Favg, vec3(1e-4));
    vec3 Fms = FssEss * Favg / denom;
    return FssEss + Fms;
}

vec3 evalDirect(vec3 N, vec3 V, vec3 L, vec3 albedo, float metal, float rough,
                vec3 F0, float clearcoat, float ccRough) {
    float NoL = max(dot(N, L), 0.0);
    if (NoL <= 0.0) return vec3(0.0);
    float NoV = max(dot(N, V), 0.001);
    vec3 H = normalize(V + L);
    float NoH = max(dot(N, H), 0.0);
    float VoH = max(dot(V, H), 0.0);

    float alpha = max(rough * rough, 0.0025);
    float D = D_GGX(NoH, alpha);
    float Vis = V_SmithGGXCorrelated(NoV, NoL, alpha);
    vec3 F = fresnelSchlick(VoH, F0);
    vec3 spec = D * Vis * F * NoL;

    // Multi-bounce compensation for energy lost by single-scatter GGX.
    vec2 brdf = envBRDFApprox(rough, NoV);
    vec3 FssEss = F0 * brdf.x + brdf.y;
    vec3 Favg = F0 + (1.0 - F0) / 21.0;
    float Ess = clamp(brdf.x + brdf.y, 0.0, 1.0);
    vec3 Fms = FssEss * Favg / max(vec3(1.0) - max(1.0 - Ess, 0.0) * Favg, vec3(1e-3));
    float msBoost = 1.0 + 0.35 * clamp(dot(Fms, vec3(1.0)) / max(dot(FssEss, vec3(1.0)), 1e-3), 0.0, 1.5);
    spec *= msBoost;

    float Fc = 0.0;
    vec3 ccSpec = vec3(0.0);
    if (clearcoat > 0.001) {
        float cr = max(ccRough, 0.012);
        float ca = cr * cr;
        float cD = D_GGX(NoH, ca);
        float cVis = V_SmithGGXCorrelated(NoV, NoL, ca);
        Fc = 0.04 + 0.96 * pow(clamp(1.0 - VoH, 0.0, 1.0), 5.0);
        ccSpec = vec3(cD * cVis * Fc * NoL) * clearcoat;
    }

    vec3 diff = albedo * (1.0 - metal) * (1.0 - F) / PI;
    float layering = 1.0 - 0.22 * Fc * clearcoat;
    return NoL * (diff * layering + spec * (1.0 - 0.30 * Fc * clearcoat) + ccSpec);
}

void main() {
    if (uClipEnable > 0.5 && dot(vWorldPos, uClipPlane.xyz) + uClipPlane.w < 0.0) discard;

    vec3 albedo = uBaseColor;
    float rough = uRoughness;
    float metal = uMetallic;
    vec3 N = normalize(vNormal);
    vec3 refUp = (abs(N.y) > 0.92) ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0);
    vec3 T = normalize(cross(refUp, N));
    vec3 B = cross(N, T);

    float rubber = 0.0;
    float damp = 0.0;
    float surfaceWetMask = 0.0;
    if (uRoadSurface == 1) {
        float lat = clamp(vUv.x * 4.0 / max(uTrackHalfWidth, 0.1), -1.0, 1.0);
        float line = 0.22 * sin(vUv.y * 1.7) + 0.12 * sin(vUv.y * 0.62 + 1.2);
        rubber = smoothstep(0.42, 0.04, abs(lat - line));
        rubber *= clamp(0.72 + 0.28 * sin(vUv.y * 23.0 + lat * 9.0), 0.0, 1.0);
        surfaceWetMask = texture(uWetMaskTex, vUv * vec2(0.42, 0.28)).r;
        damp = clamp(uWetness * (0.28 + 0.80 * surfaceWetMask) + surfaceWetMask * 0.20 * uWetness, 0.0, 1.0);
    }

    vec3 nm = vec3(0.0, 0.0, 1.0);
    if (uTexMode == 1) {
        albedo *= texture(uAlbedoTex, vUv).rgb;
        rough *= clamp(texture(uRoughTex, vUv).r, 0.05, 1.0);
        nm = texture(uNormalTex, vUv).xyz * 2.0 - 1.0;
    } else if (uTexMode == 2) {
        albedo *= texture(uAlbedoTex, vUv).rgb;
    }
    if (uNight > 0.5) albedo *= (0.86 + 0.14 * uNight);

    float wet = clamp(uWetness, 0.0, 1.0);
    albedo *= mix(1.0, 0.70, wet);
    rough = mix(rough, max(0.08, rough * 0.30), wet * 0.85);
    if (uRoadSurface == 1) {
        float gloss = max(rubber * 0.62, damp * 0.90);
        rough = mix(rough, 0.052, gloss);
        albedo *= mix(1.0, 0.80, rubber * 0.45 + damp * 0.55);
    }
    rough = clamp(rough, 0.035, 1.0);

    float normalStrength = 0.45;
    if (uRoadSurface == 1) normalStrength *= mix(1.0, 0.30, max(rubber, damp));
    N = normalize(N + (T * nm.x + B * nm.y) * normalStrength);

    vec3 V = normalize(uCamPos - vWorldPos);
    float NoV = max(dot(N, V), 0.001);
    vec3 F0 = mix(vec3(0.04), albedo, metal);
    vec3 L = normalize(uSunDir);

    float NdotL = max(dot(N, L), 0.0);
    float sh = mix(1.0, shadowPCSS(vShadow, NdotL), uShadowStrength);
    vec3 color = uSunColor * sh * evalDirect(N, V, L, albedo, metal, rough, F0, uClearcoat, uClearcoatRough);

    // Prefiltered HDR environment cubemap: rough diffuse + GGX specular + clearcoat.
    vec2 brdf = envBRDFApprox(rough, NoV);
    vec3 Fibl = multiScatterFresnel(F0, brdf);
    vec3 R = reflect(-V, N);
    float maxLod = max(uEnvMaxLod, 0.001);
    vec3 envDiff = textureLod(uEnvMap, N, max(maxLod - 0.25, 0.0)).rgb;
    vec3 envSpec = textureLod(uEnvMap, R, rough * max(maxLod - 1.0, 0.0)).rgb;
    vec3 ibl = envDiff * albedo * (1.0 - metal) * 0.85 + envSpec * Fibl * 1.05;

    if (uClearcoat > 0.001) {
        float fc = 0.04 + 0.96 * pow(clamp(1.0 - NoV, 0.0, 1.0), 5.0);
        float ccLod = clamp(uClearcoatRough, 0.01, 1.0) * maxLod;
        vec3 ccRefl = textureLod(uEnvMap, R, ccLod).rgb;
        // Clearcoat absorbs a little base energy at steep grazing angles, then
        // adds its own crisp Fresnel cubemap reflection.
        ibl *= (1.0 - 0.20 * fc * uClearcoat);
        ibl += ccRefl * fc * uClearcoat * 1.18;
    }
    ibl *= uEnvTint;

    // Subtle hemisphere fill keeps shaded props readable even with a fallback cube.
    float hemi = 0.5 + 0.5 * N.y;
    vec3 hemiAmb = mix(uAmbient * 0.55, uAmbient * 1.15, hemi) * albedo * (1.0 - metal) * 0.16;

    float carOcc = 0.0;
    vec3 bounce = vec3(0.0);
    if (uCarMode > 0.5) {
        vec3 rel = vWorldPos - uCarOrigin;
        float lx = dot(rel, uCarRight);
        float lz = dot(rel, uCarFwd);
        float ly = max(rel.y, 0.0);

        // Analytical ground-plane bounce occlusion under the floor, sidepods
        // and all four tyre contact patches.
        float underBody = smoothstep(1.18, 0.72, abs(lx)) * smoothstep(3.10, 2.45, abs(lz));
        float nearGround = 1.0 - smoothstep(0.02, 0.60, ly);
        float floorOcc = underBody * nearGround;
        vec2 d1 = vec2(lx - uCarWheelX, lz - uCarWheelZ);
        vec2 d2 = vec2(lx + uCarWheelX, lz - uCarWheelZ);
        vec2 d3 = vec2(lx - uCarWheelX, lz + uCarWheelZ);
        vec2 d4 = vec2(lx + uCarWheelX, lz + uCarWheelZ);
        float wheelDist = min(min(length(d1), length(d2)), min(length(d3), length(d4)));
        float tyreOcc = (1.0 - smoothstep(0.18, 0.78, wheelDist)) * (1.0 - smoothstep(0.04, 0.78, ly));
        float downFace = 0.55 + 0.45 * max(-N.y, 0.0);
        carOcc = clamp(max(floorOcc, tyreOcc * 0.88), 0.0, 1.0) * downFace;

        ibl *= mix(1.0, 0.34, carOcc);
        hemiAmb *= mix(1.0, 0.42, carOcc);
        vec3 groundBounce = (uAmbient * 0.85 + uSunColor * max(L.y, 0.0) * 0.22) * albedo;
        bounce = groundBounce * (0.12 * max(-N.y, 0.0) + 0.06 * carOcc) * (1.0 - 0.72 * carOcc);
    }
    color += ibl + hemiAmb + bounce;

    // Point lights (floodlights, tunnel lamps, player headlight).
    for (int i = 0; i < 8; i++) {
        if (i >= uNumLights) break;
        vec3 lp = uLights[i].xyz;
        float range = uLights[i].w;
        vec3 toL = lp - vWorldPos;
        float dist = length(toL);
        if (dist > range) continue;
        vec3 Lp = toL / max(dist, 0.001);
        float atten = pow(clamp(1.0 - dist / range, 0.0, 1.0), 1.8);
        if (i == uNumLights - 1 && uHeadlight > 0.0) {
            float cone = smoothstep(0.55, 0.92, dot(-Lp, normalize(uPlayerFwd)));
            atten *= mix(0.25, 1.0, cone) * uHeadlight;
        }
        color += uLightColor[i] * atten * 1.35 * evalDirect(N, V, Lp, albedo, metal, rough, F0, uClearcoat, uClearcoatRough);
    }

    color += uEmissive * (1.0 + 2.2 * uNight);

    // Rain sheen along silhouette.
    if (uRain > 0.02) {
        float rim = pow(1.0 - NoV, 3.0);
        color += vec3(0.55, 0.62, 0.70) * rim * uRain * 0.10;
    }

    // Planar track reflections with Schlick Fresnel F0=0.04, normal-map distortion
    // and sharper mirror response along the rubbered line / damp patches.
    if (uRoadSurface == 1 && uHasReflection > 0.5) {
        vec4 rc = uReflectionVP * vec4(vWorldPos, 1.0);
        if (rc.w > 0.001) {
            vec2 ruv = rc.xy / rc.w * 0.5 + 0.5;
            float grain = texture(uNormalTex, vUv * 3.7).x - 0.5;
            float gloss = max(rubber, damp);
            vec2 distort = vec2(N.x, N.z) * (1.0 - 0.72 * gloss) + vec2(grain, -grain) * 0.12;
            ruv += distort * mix(0.055, 0.010, gloss) / max(rc.w, 0.35);
            ruv = clamp(ruv, vec2(0.002), vec2(0.998));

            vec3 refl = texture(uReflectionTex, ruv).rgb;
            float blurAmt = 1.0 - gloss;
            if (blurAmt > 0.05) {
                vec2 off = vec2(0.0, 0.0042 * blurAmt);
                vec3 soft = texture(uReflectionTex, clamp(ruv + off, vec2(0.002), vec2(0.998))).rgb;
                soft += texture(uReflectionTex, clamp(ruv - off, vec2(0.002), vec2(0.998))).rgb;
                refl = mix(refl, soft * 0.5, 0.65 * blurAmt);
            }

            float fresnel = 0.04 + 0.96 * pow(clamp(1.0 - max(dot(N, V), 0.0), 0.0, 1.0), 5.0);
            float camDist = length(uCamPos - vWorldPos);
            float distFade = 1.0 - smoothstep(75.0, 245.0, camDist);
            float weight = mix(0.30, 0.92, gloss) * (0.72 + 0.28 * fresnel) * distFade;
            vec3 planar = refl * fresnel * weight * (1.12 + damp * 0.38);
            planar *= mix(vec3(0.82, 0.84, 0.88), vec3(1.0), gloss);
            color = color * (1.0 - 0.32 * fresnel * gloss) + planar;
        }
    }

    // Rayleigh/Mie aerial perspective across distant hills, grandstands and props.
    float distCam = length(uCamPos - vWorldPos);
    float fog = clamp(1.0 - exp(-distCam * uFogDensity), 0.0, 0.94);
    vec3 viewDir = normalize(vWorldPos - uCamPos);
    float sunAlign = max(dot(viewDir, L), 0.0);
    float horizonGlow = clamp(1.0 - abs(viewDir.y) * 2.4, 0.0, 1.0);
    vec3 haze = mix(uFogColor, uFogColor * vec3(1.14, 0.96, 0.84), horizonGlow * 0.45);
    haze += uSunColor * (pow(sunAlign, 8.0) * 0.22 + pow(sunAlign, 64.0) * 0.38) * (1.0 - uNight * 0.68);
    color = mix(color, haze, fog);

    fragColor = vec4(color, uAlpha);
}
"""

    // ------------------------------------------------------------------
    // Atmospheric sky: Rayleigh/Mie scattering + solar disc + shafts
    // ------------------------------------------------------------------
    val skyVert = """#version 300 es
precision highp float;
precision highp int;
out vec2 vNdc;
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2)) * 2.0 - 1.0;
    vNdc = p;
    gl_Position = vec4(p, 1.0, 1.0);
}
"""

    val skyFrag = """#version 300 es
precision highp float;
precision highp int;
in vec2 vNdc;
out vec4 fragColor;
uniform mat4 uInvViewProj;
uniform vec3 uCamPos;
uniform vec3 uSunDir;
uniform vec3 uSunColor;
uniform vec3 uSkyTop;
uniform vec3 uSkyHorizon;
uniform vec3 uFogColor;
uniform float uNight;
uniform float uRain;
uniform float uClipEnable;
uniform vec4 uClipPlane;

void main() {
    vec4 far = uInvViewProj * vec4(vNdc, 1.0, 1.0);
    vec3 wp = far.xyz / far.w;
    vec3 dir = normalize(wp - uCamPos);
    if (uClipEnable > 0.5 && dot(wp, uClipPlane.xyz) + uClipPlane.w < 0.0) discard;

    vec3 sun = normalize(uSunDir);
    float cosT = clamp(dot(dir, sun), -1.0, 1.0);
    float h = clamp(dir.y, -0.25, 1.0);

    // Sky dome gradient from theme palette.
    float skyT = pow(clamp(dir.y, 0.0, 1.0), 0.55);
    vec3 col = mix(uSkyHorizon, uSkyTop, skyT);
    if (dir.y < 0.0) col = mix(uSkyHorizon, uFogColor * 0.62, clamp(-dir.y * 4.5, 0.0, 1.0));

    // Horizon haze band warmed by forward scattering.
    float band = exp(-abs(dir.y) * 11.0);
    vec3 hazeCol = mix(uFogColor, uSkyHorizon, 0.55) + uSunColor * max(cosT, 0.0) * 0.12;
    col = mix(col, hazeCol, band * 0.32);

    // Rayleigh phase + Mie forward scattering halo.
    float rayleigh = 0.75 * (1.0 + cosT * cosT);
    float g = 0.76;
    float denom = max(1.0 + g * g - 2.0 * g * cosT, 0.001);
    float mie = clamp((1.0 - g * g) / pow(denom, 1.5) * 0.18, 0.0, 12.0);
    float above = smoothstep(-0.10, 0.25, dir.y);
    col += uSunColor * (0.10 * rayleigh + 0.55 * mie) * above;

    // Bright forward-scattered solar corona + HDR disc (feeds bloom).
    float haloOuter = pow(max(cosT, 0.0), 24.0);
    float haloInner = pow(max(cosT, 0.0), 220.0);
    float disc = smoothstep(0.99955, 0.99986, cosT);
    float lowSun = clamp(1.0 - sun.y * 2.4, 0.0, 1.0);
    col += uSunColor * (haloOuter * 0.24 + haloInner * 1.9);
    col += uSunColor * disc * (18.0 + 16.0 * lowSun) * (1.0 - uNight * 0.55);

    // Subtle crepuscular sun-glare shafts when looking toward a low sun.
    if (uNight < 0.5) {
        vec3 sr = cross(sun, vec3(0.0, 1.0, 0.0));
        sr = normalize(sr + vec3(1e-4, 0.0, 0.0));
        vec3 su = cross(sr, sun);
        vec2 sp = vec2(dot(dir, sr), dot(dir, su));
        float ang = atan(sp.y, sp.x);
        float shafts = 0.5 + 0.5 * sin(ang * 13.0 + 2.0 * sin(ang * 4.3));
        shafts *= 0.55 + 0.45 * sin(ang * 7.0 + 1.3);
        shafts = pow(max(shafts, 0.0), 2.2) * pow(max(cosT, 0.0), 4.0);
        shafts *= smoothstep(0.50, 0.0, abs(dir.y - sun.y * 0.30)) * lowSun;
        col += uSunColor * shafts * 0.34;
    }

    if (uNight > 0.5) {
        vec3 gdir = floor(dir * 210.0);
        float star = fract(sin(dot(gdir, vec3(12.9898, 78.233, 37.719))) * 43758.5453);
        float glow = step(0.9972, star) * smoothstep(0.02, 0.30, dir.y);
        col += vec3(0.85, 0.92, 1.0) * glow * uNight * (0.55 + 0.45 * sin(star * 80.0));
    }

    // Soft cloud bands.
    float c = sin(dir.x * 9.0 + dir.z * 5.0) * 0.5 + 0.5;
    c *= sin(dir.z * 14.0 - dir.x * 4.0) * 0.5 + 0.5;
    col = mix(col, col * 1.12 + vec3(0.04), c * 0.25 * (1.0 - uNight));

    // Rain overcast desaturation and faint streaks.
    float lum = dot(col, vec3(0.299, 0.587, 0.114));
    col = mix(col, vec3(lum) * vec3(0.72, 0.76, 0.82), uRain * 0.58);
    col += (sin(dir.x * 141.0 + dir.y * 93.0) * sin(dir.z * 117.0)) * 0.006 * uRain;

    fragColor = vec4(max(col, vec3(0.0)), 1.0);
}
"""

    // ------------------------------------------------------------------
    // Shadow depth pass
    // ------------------------------------------------------------------
    val depthVert = """#version 300 es
precision highp float;
precision highp int;
layout(location=0) in vec3 aPos;
uniform mat4 uModel;
uniform mat4 uLightSpace;
void main() {
    gl_Position = uLightSpace * uModel * vec4(aPos, 1.0);
}
"""

    val depthFrag = """#version 300 es
precision highp float;
precision highp int;
void main() {
}
"""

    // ------------------------------------------------------------------
    // Particle / skid / rain batched effects
    // ------------------------------------------------------------------
    val fxVert = """#version 300 es
precision highp float;
precision highp int;
layout(location=0) in vec3 aPos;
layout(location=1) in vec4 aColor;
uniform mat4 uViewProj;
uniform float uPointScale;
out vec4 vColor;
void main() {
    vec4 p = uViewProj * vec4(aPos, 1.0);
    gl_Position = p;
    gl_PointSize = clamp(uPointScale / max(p.w, 0.4), 1.0, 48.0);
    vColor = aColor;
}
"""

    val fxFrag = """#version 300 es
precision highp float;
precision highp int;
in vec4 vColor;
uniform int uRound;
out vec4 fragColor;
void main() {
    if (uRound == 1) {
        vec2 c = gl_PointCoord - vec2(0.5);
        if (dot(c, c) > 0.25) discard;
    }
    fragColor = vColor;
}
"""

    // ------------------------------------------------------------------
    // HDR bloom pyramid + ACES Filmic composite
    // ------------------------------------------------------------------
    val fsVert = """#version 300 es
precision highp float;
precision highp int;
out vec2 vUv;
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2)) * 2.0 - 1.0;
    vUv = p * 0.5 + 0.5;
    gl_Position = vec4(p, 0.0, 1.0);
}
"""

    val bloomExtractFrag = """#version 300 es
precision highp float;
precision highp int;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uSceneTex;
uniform vec2 uTexel;
uniform float uThreshold;
uniform float uKnee;

void main() {
    vec3 c = texture(uSceneTex, vUv + uTexel * vec2( 0.5,  0.5)).rgb;
    c += texture(uSceneTex, vUv + uTexel * vec2(-0.5,  0.5)).rgb;
    c += texture(uSceneTex, vUv + uTexel * vec2( 0.5, -0.5)).rgb;
    c += texture(uSceneTex, vUv + uTexel * vec2(-0.5, -0.5)).rgb;
    c *= 0.25;
    float brightness = max(c.r, max(c.g, c.b));
    float knee = max(uThreshold * uKnee, 1e-4);
    float soft = clamp(brightness - uThreshold + knee, 0.0, 2.0 * knee);
    soft = soft * soft / (4.0 * knee);
    float contribution = max(soft, brightness - uThreshold) / max(brightness, 1e-4);
    fragColor = vec4(max(c * contribution, vec3(0.0)), 1.0);
}
"""

    val bloomDownFrag = """#version 300 es
precision highp float;
precision highp int;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uTex;
uniform vec2 uTexel;

void main() {
    vec3 c = texture(uTex, vUv + uTexel * vec2( 0.5,  0.5)).rgb;
    c += texture(uTex, vUv + uTexel * vec2(-0.5,  0.5)).rgb;
    c += texture(uTex, vUv + uTexel * vec2( 0.5, -0.5)).rgb;
    c += texture(uTex, vUv + uTexel * vec2(-0.5, -0.5)).rgb;
    fragColor = vec4(c * 0.25, 1.0);
}
"""

    val bloomBlurFrag = """#version 300 es
precision highp float;
precision highp int;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uTex;
uniform vec2 uDir;

void main() {
    // Linear-sampling 5-tap approximation of a 9-tap separable Gaussian.
    vec3 c = texture(uTex, vUv).rgb * 0.2270270270;
    c += texture(uTex, vUv + uDir * 1.3846153846).rgb * 0.3162162162;
    c += texture(uTex, vUv - uDir * 1.3846153846).rgb * 0.3162162162;
    c += texture(uTex, vUv + uDir * 3.2307692308).rgb * 0.0702702703;
    c += texture(uTex, vUv - uDir * 3.2307692308).rgb * 0.0702702703;
    fragColor = vec4(max(c, vec3(0.0)), 1.0);
}
"""

    val compositeFrag = """#version 300 es
precision highp float;
precision highp int;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uSceneTex;
uniform sampler2D uBloomHalfTex;
uniform sampler2D uBloomQuarterTex;
uniform float uBloomStrength;
uniform float uQuarterStrength;
uniform float uExposure;
uniform float uVignette;
uniform float uDither;

vec3 acesFilmic(vec3 x) {
    const float a = 2.51;
    const float b = 0.03;
    const float c = 2.43;
    const float d = 0.59;
    const float e = 0.14;
    return clamp((x * (a * x + b)) / (x * (c * x + d) + e), 0.0, 1.0);
}

vec3 linearToSrgb(vec3 c) {
    vec3 lo = c * 12.92;
    vec3 hi = 1.055 * pow(max(c, vec3(0.0)), vec3(1.0 / 2.4)) - 0.055;
    return mix(lo, hi, step(vec3(0.0031308), c));
}

void main() {
    vec3 hdr = texture(uSceneTex, vUv).rgb;
    vec3 bloom = texture(uBloomHalfTex, vUv).rgb;
    if (uQuarterStrength > 0.001) {
        bloom += texture(uBloomQuarterTex, vUv).rgb * uQuarterStrength;
    }
    hdr += bloom * uBloomStrength;

    // Subtle grazing vignette.
    vec2 ndc = vUv * 2.0 - 1.0;
    float rad = length(ndc * vec2(0.92, 1.0));
    hdr *= 1.0 - uVignette * pow(clamp(rad, 0.0, 1.5), 2.4);

    hdr *= uExposure;
    vec3 mapped = acesFilmic(hdr);
    vec3 srgb = linearToSrgb(mapped);

    // Ultra-light interleaved gradient noise dither kills sky banding.
    float ign = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
    srgb += (ign - 0.5) / 255.0 * uDither;

    fragColor = vec4(clamp(srgb, 0.0, 1.0), 1.0);
}
"""
}
