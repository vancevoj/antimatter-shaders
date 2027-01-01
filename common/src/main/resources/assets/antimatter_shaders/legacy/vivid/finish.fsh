#version 330 core
#define AM_LEVEL 1
#define AM_FRAGMENT 1
#define AM_SKY_VISIBLE 1
#define AM_SUN_VISIBLE 1
#define AM_DAY 1
#define AM_NIGHT 0
#define AM_UNDERWATER 0
#define AM_IN_LAVA 0
#define AM_RAINING 0
#define AM_THUNDER 0
#define VIVID 1
#define RAIN 0.33
#define EXPOSURE 1.0
#define WATER_CLARITY 1.0
#define HAZE 1.0
#define LAMP_STRENGTH 1.0
#define AM_WATER_MASK 1
uniform mat4 gbufferProjection, gbufferProjectionInverse;
uniform mat4 gbufferModelView, gbufferModelViewInverse;
uniform mat4 nativeShadowMatrix;
uniform vec3 fogColor, skyColor;
uniform vec4 nativeSunDir, nativeControls;
uniform ivec3 cameraPositionInt;
uniform vec3 cameraPositionFract;
uniform float eyeAltitude, viewWidth, viewHeight, near, far;
uniform float frameTimeCounter, rainStrength, wetness, nightVision, blindness;
uniform int isEyeInWater, dhRenderDistance;
uniform bool hasSkylight, hasCeiling;
uniform ivec2 eyeBrightnessSmooth;
#define am_view gbufferModelView
#define am_viewInv gbufferModelViewInverse
#define am_proj gbufferProjection
#define am_projInv gbufferProjectionInverse
#define am_shadowMatrix nativeShadowMatrix
#define am_sunDir nativeSunDir
#define am_fogColor vec4(fogColor,1.0)
#define am_skyColor vec4(skyColor,1.0)
#define am_screen vec4(viewWidth,viewHeight,1.0/viewWidth,1.0/viewHeight)
#define am_time vec4(frameTimeCounter,0.0,0.0,0.0)
#define am_weather vec4(rainStrength,0.0,wetness,float(isEyeInWater))
#define am_camera vec4(vec3(cameraPositionInt & ivec3(1023,-1,1023)) + cameraPositionFract, near)
#define AM_CLOUD_ORIGIN (vec2(cameraPositionInt.xz & ivec2(8191)) + cameraPositionFract.xz)
#define am_cameraDelta vec4(0.0,0.0,0.0,max(far,float(dhRenderDistance)))
#define am_eye vec4(vec2(eyeBrightnessSmooth.yx) / 240.0,nightVision,blindness)
#define am_state ivec4(1,0,2, (4))
#define am_shadowInfo vec4(0.0,1.0/1.0,0,0.0)
#define am_lampTint(pos,normal,warm) (warm)
#define am_target vec4(vec2(viewWidth,viewHeight),1.0/vec2(viewWidth,viewHeight))
#define am_reset 0.0
uniform sampler2D colortex0;
uniform sampler2D depthtex0;
uniform sampler2D depthtex1;
uniform sampler2D colortex2;
uniform sampler2D colortex7;
#define AM_FRAME 1
uniform sampler2D colortex6;
vec4 am_frame(ivec2 p) { return texelFetch(colortex6, p, 0); }
vec4 am_frameSample(vec2 uv) { return texture(colortex6, uv); }
#define AM_SOLID 0
#define AM_CUTOUT 1
#define AM_TRANSLUCENT 2
#define AM_TRIPWIRE 3
float am_luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
vec3 am_viewPos(vec2 uv, float depth) {
    vec4 p = am_projInv * vec4(vec3(uv, depth) * 2.0 - 1.0, 1.0);
    return p.xyz / p.w;
}
vec3 am_playerPos(vec2 uv, float depth) { return (am_viewInv * vec4(am_viewPos(uv, depth), 1.0)).xyz; }
float am_linearDepth(float depth) {
    float z = depth * 2.0 - 1.0;
    return -(am_projInv[2][2] * z + am_projInv[3][2]) / (am_projInv[2][3] * z + am_projInv[3][3]);
}
vec3 am_viewDir(vec2 uv) {
    return normalize(vec3((uv * 2.0 - 1.0) * vec2(am_projInv[0][0], am_projInv[1][1]), -1.0));
}
vec2 am_octEncode(vec3 n) {
    n /= abs(n.x) + abs(n.y) + abs(n.z);
    vec2 e = n.z >= 0.0 ? n.xy : (1.0 - abs(n.yx)) * vec2(n.x >= 0.0 ? 1.0 : -1.0, n.y >= 0.0 ? 1.0 : -1.0);
    return e * 0.5 + 0.5;
}
vec3 am_octDecode(vec2 e) {
    e = e * 2.0 - 1.0;
    vec3 n = vec3(e, 1.0 - abs(e.x) - abs(e.y));
    float t = max(-n.z, 0.0);
    n.xy += vec2(n.x >= 0.0 ? -t : t, n.y >= 0.0 ? -t : t);
    return normalize(n);
}
vec2 am_uv;
#line 1
float sat(float x) { return clamp(x, 0.0, 1.0); }
float sq(float x) { return x*x; }
float pow4(float x) { x *= x; return x*x; }
float pow5(float x) { return pow4(x)*x; }
vec3 unit(vec3 v) { return v*inversesqrt(max(dot(v,v), 1e-9)); }
bool openWorld() { return (am_state.w & 12) != 0; }
float dayLight() { return smoothstep(-0.14,0.26,am_sunDir.y); }
float goldenHour() { return 1.0 - smoothstep(0.0,0.43,abs(am_sunDir.y - 0.055)); }
float clearSky() { return 1.0 - am_weather.x; }
float sunlight() { return smoothstep(0.00,0.15,abs(am_sunDir.y)) * sq(clearSky()); }
vec3 lightDir() { return am_sunDir.y >= 0.0 ? am_sunDir.xyz : -am_sunDir.xyz; }
vec3 lampColor(int id) {
    if (id == 11) return vec3(1.000,0.280,0.060);
    if (id == 12) return vec3(0.070,0.790,1.000);
    if (id == 13) return vec3(0.460,1.000,0.910);
    if (id == 14) return vec3(1.000,0.048,0.027);
    if (id == 15) return vec3(0.660,0.220,1.000);
    if (id == 16) return vec3(0.320,1.000,0.380);
    if (id == 17) return vec3(1.000,0.700,0.260);
    if (id == 18) return vec3(0.880,0.810,1.000);
    if (id == 19) return vec3(0.060,0.430,1.000);
    return vec3(1.00,0.49,0.15);
}


vec3 skyTop() { return am_frame(ivec2(0,63)).rgb; }
vec3 skyLine() { return am_frame(ivec2(1,63)).rgb; }
vec3 sunTint() { return am_frame(ivec2(2,63)).rgb; }
vec3 shadeTint() { return am_frame(ivec2(3,63)).rgb; }
vec4 field(vec2 lattice) {
    vec2 p = fract(lattice*(1.0/62.0))*62.0;
    return am_frameSample((p+0.5)*(1.0/64.0));
}
vec4 roundField(vec2 lattice) {
    vec2 f = fract(lattice);
    return field(floor(lattice) + f*f*(3.0-2.0*f));
}
vec3 air(vec3 dir) {
    float mu = sat(dot(dir,am_sunDir.xyz));
    vec3 c = mix(skyLine(),skyTop(),1.0 - pow4(1.0 - sat(dir.y)));
    float band = (1.0-smoothstep(0.0,0.39,abs(dir.y))) * goldenHour();
    c += vec3(0.46,0.167,0.038) * band * (0.25+0.75*mu) * clearSky();
    c += vec3(0.26,0.194,0.101) * pow4(pow4(mu)) * clearSky() * smoothstep(-0.18,0.12,am_sunDir.y);
    return c;
}


vec2 ripples(vec3 pos, float d) {
    if (d > 100.0) return vec2(0.0);
    vec2 plane = (pos.xz + am_camera.xz) * (62.0/1024.0);
    vec2 a = field(plane*vec2(50.0,25.0) + vec2(0.31,0.21)*am_time.x).rg;
    vec2 b = field(plane.yx*16.0 - vec2(0.177,0.282)*am_time.x).gb;
    return (a+b-1.0)*(0.090+0.085*am_weather.x)*(1.0-smoothstep(18.0,100.0,d));
}

vec3 aquatic(float column) {
    float depth = 1.0-exp2(-max(column,0.0)*(0.175/WATER_CLARITY));
#ifdef CINEMA
    return mix(vec3(0.040,0.205,0.222),vec3(0.010,0.064,0.104),depth)*(1.0-0.42*am_weather.x);
#else
    return mix(vec3(0.093,0.666,0.804),vec3(0.035,0.259,0.514),depth);
#endif
}

vec3 waterGlint(vec3 reflected) {
    float g = sat(dot(reflected,lightDir()));
    float spark = pow4(pow4(pow4(pow4(g))));
    return mix(vec3(0.34,0.58,0.96),vec3(1.0,0.80,0.47),dayLight())
           * spark*(0.34 + 1.65*spark)*clearSky();
}

float reflectance(vec3 n, vec3 ray) {
    float angle = pow5(1.0-sat(abs(dot(n,ray))));
#ifdef CINEMA
    return 0.085+0.840*angle;
#else
    return 0.161+0.785*angle;
#endif
}

// By how much a drop is brighter than the sky behind it.
vec3 rainShine() { return vec3(0.115,0.128,0.148)*(0.30+0.95*dayLight()); }
// The color of a drop. ray: where one looks, open: how much sky it gets.
vec3 dropColor(vec3 ray, float open) { return air(vec3(ray.x,max(ray.y,0.0),ray.z))+rainShine()*(0.30+0.70*open); }
vec3 flakeColor(float open) { return (skyLine()*0.62+skyTop()*0.34)*(0.35+0.65*open)*1.18; }

vec3 develop(vec3 c, float edge) {
    vec3 excess = max(c - 0.68,vec3(0.0));
    vec3 tone = min(c,vec3(0.68)) + excess / (1.0 + 2.12 * excess);
    float y = am_luma(tone);
    return mix(vec3(y),tone,1.17) * (1.0 - 0.04 * edge);
}


vec3 reflection(vec3 start, vec3 ray, vec3 fallback, float d) {
    if (d > 94.0) return fallback;
    vec4 clip = am_proj*vec4(start,1.0);
    vec4 stepClip = am_proj*vec4(mat3(am_view)*ray,0.0);
    // March in projective texture space. The origin and stride are transformed
    // once. The growing step preserves reach in the cheaper medium preset.
    clip.xyz = 0.5*(clip.xyz + clip.w);
    stepClip.xyz = 0.5*(stepClip.xyz + stepClip.w);
    stepClip *= 0.18+d*0.047;
    const int steps = AM_LEVEL > 1 ? 8 : 6;
    for (int i=0;i<steps;++i) {
        vec4 last = clip;
        clip += stepClip;
        if (clip.w < 0.035) break;
        vec3 p = clip.xyz/clip.w;
        if (any(greaterThanEqual(abs(p-0.5),vec3(0.5)))) break;
        float depth = texture(depthtex1, p.xy).rrrr.r;
        if (depth < p.z) {
            float prev = last.z/max(last.w,1e-4);
            float error = (p.z-depth)/max(abs(p.z-prev),1e-6);
            vec2 edge = min(p.xy,1.0-p.xy);
            float valid = smoothstep(0.0,0.072,min(edge.x,edge.y))*(1.0-smoothstep(0.7,2.2,error));
            valid *= 1.0-smoothstep(52.0,94.0,d);
            return mix(fallback, texture(colortex0, p.xy).rgb,valid);
        }
        stepClip *= AM_LEVEL > 1 ? 1.78 : 2.295;
    }
    return fallback;
}

vec3 surface(vec3 behind, float z, vec4 data) {
    // A water surface must be in front of the opaque scene on this ray.
    float opaque = texelFetch(depthtex1, ivec2(gl_FragCoord.xy), 0).rrrr.r;
    if (opaque <= z) return behind;
    vec2 uv = gl_FragCoord.xy*am_target.zw;
    vec4 point = am_projInv*vec4(vec3(uv,z)*2.0-1.0,1.0);
    float w = max(point.w,1e-7);
    vec3 view = point.xyz / w;
    vec3 pos = (am_viewInv*vec4(view,1.0)).xyz;
    float d = max(length(view),0.0001);
    vec3 ray = (mat3(am_viewInv)*view)/d;
    // A second depth on the same perspective ray changes only reciprocal w.
    float below = max(w + am_projInv[2].w*(2.0*(opaque-z)),1e-7);
    float column = max(0.0, d*(w/below-1.0));
    vec2 slope = ripples(pos,d);
    vec3 n = unit(vec3(slope.x,1.0,slope.y));
    vec3 reflected = reflect(ray,n);
    float gloss = reflectance(n,ray);
    float exposure = sat(data.g*data.g+0.042);
    vec3 mirror = reflection(view,reflected,air(reflected)*exposure,d);
    vec3 body = aquatic(column)*(0.395+0.605*dayLight())*exposure;
    if (data.r > 0.01) body += 0.5*am_lampTint(pos,vec3(0.0,1.0,0.0),vec3(1.0,0.67,0.318))*pow4(data.r);
    vec3 water = mix(body,mirror,gloss) + waterGlint(reflected)*exposure;
    float path = min(d,100.0)+0.28*max(d-100.0,0.0);
    float mist = max(smoothstep(0.625,0.985,length(pos.xz)/max(am_cameraDelta.w,1.0)),1.0-exp2(-HAZE*path*0.0031));
    float depth = 1.0-exp2(-column*(0.175/WATER_CLARITY));
    float alpha = sat(0.23+0.63*depth+0.58*gloss+mist);
#ifdef CINEMA
    // Real water swallows red first and the rest with depth.
    behind *= exp2(-min(column,40.0)*vec3(0.34,0.115,0.095));
#endif
    return mix(behind,mix(water,skyLine(),mist),alpha);
}

vec4 am_run_0() {
    vec3 color = texelFetch(colortex0, ivec2(gl_FragCoord.xy), 0).rgb;
    float z = texelFetch(depthtex0, ivec2(gl_FragCoord.xy), 0).rrrr.r;
    vec4 data = texelFetch(colortex2, ivec2(gl_FragCoord.xy), 0);
#ifdef AM_WATER_MASK
    bool wet = data.g > (0.5/255.0);
if (wet) z = min(z, 1.0 - (round(data.b*65535.0) + data.a) / 65536.0);

    data.g = max(0.0, (data.g*255.0-1.0)/254.0);
#else
    bool wet = abs(data.b-1.0/255.0)<0.0018;
#endif
    if (wet && z < 1.0 && am_weather.w < 0.5) {
        color = surface(color,z,data);
#ifdef AM_FALL_MASK
        // Rain and snow in front of the water. The water was just painted over them, so they come back on top.
        if (data.b+data.a > 0.002) {
            vec3 ray = unit(mat3(am_viewInv)*am_viewDir(gl_FragCoord.xy*am_target.zw));
            color = mix(color,dropColor(ray,1.0),1.0-exp(-data.b));
            color = mix(color,flakeColor(1.0),1.0-exp(-data.a));
        }
#endif
    }
#ifdef CINEMA
#if am_not_an_input_clouds
    if (z >= 1.0) {
        vec4 cloud = am_not_an_input_clouds;
        color = color*(1.0-cloud.a) + cloud.rgb*(1.0/0.57);
    }
#endif
#if !defined(AM_LOCAL_LIGHTS) && !defined(AM_WATER_MASK)
    if (data.x > 0.04 && data.w < 0.01) {
        vec4 lamp = am_not_an_input_tint;
        float weight = lamp.a*data.x*(1.0-0.87*data.y*dayLight());
        color *= mix(vec3(1.0),sqrt(0.16 + lamp.rgb*vec3(1.07,1.92,3.56)),sat(weight*LAMP_STRENGTH));
    }
#endif
#endif
    vec4 veil = texture(colortex7, gl_FragCoord.xy*am_target.zw);
    color += veil.rgb*0.089 + vec3(0.119,0.081,0.052)*veil.a;
    if (am_weather.w == 1.0) {
        float d = length(am_viewPos((gl_FragCoord.xy*am_target.zw),z));
        vec3 ray = unit(mat3(am_viewInv)*am_viewDir((gl_FragCoord.xy*am_target.zw)));
        float sky = sat(am_eye.x*1.35);
        float day = dayLight()*sky;
#ifdef VIVID
        vec3 bright = vec3(0.014,0.455,0.641);
#else
        vec3 bright = vec3(0.020,0.262,0.352);
#endif
        vec3 water = mix(vec3(0.017,0.063,0.125),bright,(0.25+0.75*day)*(0.29+0.71*sky));
        water *= 1.0 + day*(0.37*ray.y+0.40*pow4(sat(dot(ray,am_sunDir.xyz))));
        // Sunbeams are confined to the water column below the surface.
        if (day > 0.05 && ray.y > -0.24 && am_sunDir.y > 0.08) {
            vec2 across = ray.xz * am_sunDir.y - am_sunDir.xz*ray.y;
            vec2 az = across*inversesqrt(max(dot(across,across),1e-4));
            float band = field(az*31.74+0.33*am_time.x).g;
            float facing = sat(dot(ray,am_sunDir.xyz));
            float shaft = day * clearSky() * smoothstep(-0.24,0.47,ray.y)
                        * smoothstep(0.08,0.42,am_sunDir.y)*(0.25+0.75*facing);
            water += vec3(0.126,0.272,0.233)*shaft*(sq(band)+pow4(pow4(facing)));
        }
        color = mix(color*vec3(0.55,0.99,1.13),water,1.0-exp2(-d*0.076/WATER_CLARITY));
    } else if (am_weather.w > 1.0) {
        color = mix(color,am_fogColor.rgb,sat(0.8*length(am_viewPos((gl_FragCoord.xy*am_target.zw),z))));
    }
    vec2 q = (gl_FragCoord.xy*am_target.zw)-0.5;
    color = develop(max(color*EXPOSURE,vec3(0)),dot(q,q));
    if (am_eye.w > 0.0) {
        float mist = smoothstep(1.5,6.5,length(am_viewPos((gl_FragCoord.xy*am_target.zw),z)));
        color *= 1.0-am_eye.w*(0.18+0.81*mist);
    }
    return vec4(color,1.0);
}
layout(location = 0) out vec4 am_out;
void main() {
    am_uv = gl_FragCoord.xy * am_target.zw;
    am_out = am_run_0();
}
