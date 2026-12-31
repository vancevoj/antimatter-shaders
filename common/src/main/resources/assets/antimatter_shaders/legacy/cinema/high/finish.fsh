#version 330 core
#define AM_LEVEL 2
#define AM_FRAGMENT 1
#define AM_SKY_VISIBLE 1
#define AM_SUN_VISIBLE 1
#define AM_DAY 1
#define AM_NIGHT 0
#define AM_UNDERWATER 0
#define AM_IN_LAVA 0
#define AM_RAINING 0
#define AM_THUNDER 0
#define CINEMA 1
#define RAIN 0.30
#define EXPOSURE 1.0
#define WATER_CLARITY 1.0
#define HAZE 1.0
#define SOFTNESS 0.68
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
#define am_state ivec4(2,0,2, (4))
#define am_shadowInfo vec4(0.0,1.0/1.0,0,0.0)
#define am_lampTint(pos,normal,warm) (warm)
uniform sampler3D nativeNoise;
#define am_noise(p) textureLod(nativeNoise,p,0.0)
#define am_target vec4(vec2(viewWidth,viewHeight),1.0/vec2(viewWidth,viewHeight))
#define am_reset 0.0
uniform sampler2D colortex0;
uniform sampler2D depthtex0;
uniform sampler2D depthtex1;
uniform sampler2D colortex2;
uniform sampler2D colortex9;
uniform sampler2D colortex8;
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

#ifdef CINEMA

#ifndef AM_CLOUD_ORIGIN
#define AM_CLOUD_ORIGIN am_camera.xz
#endif

// Where clouds stand, for the clouds and for the shadows they throw on the land.
// The world repeats every 8192 blocks for the eye's place, so every pattern takes a whole number of turns in it.
const float TURN = 1.0/8192.0;
const float BASE = 192.0, TOP = 520.0, TALL = TOP-BASE;

// One turn of the clock's hour carries the sky once around: 2.3 blocks a second, without a jump.
vec2 wind() { return vec2(am_time.x*(8192.0/3600.0),0.0); }

// x: how firmly a cloud stands here (below 0: how clear the sky is), y: how tall it grows, z: where its base lies
vec3 weatherMap(vec2 p) {
    vec4 n = am_noise(vec3(p*(3.0*TURN),0.13));
    float firm = (n.r*0.70+n.g*0.30-mix(0.480,0.13,am_weather.x))*5.24;
    float tall = mix(0.18+0.82*sat(firm)*sat((n.b*0.6+n.a*0.4-0.20)*2.174),0.55,am_weather.x);
    return vec3(min(firm,1.0),tall,(0.11+0.20*am_weather.x)*mix(n.a,n.b,0.5*am_weather.x));
}


// Clouds as banks of water droplets. A map of the weather says where a tower stands and how tall it grows, a volume
// of noise gives it its lumps, and the light is worked out from the droplets the sun's rays have passed.
// Low has no passes of its own for the clouds and draws them with the sky, so they get by with fewer looks at the volume.
const bool PLAIN = am_state.x == 0;
const int TAPS = PLAIN ? 1 : 4;

float remap(float x, float a, float b) { return sat((x-a)/(b-a)); }

// The shape without its fine edges. h: 0 at the base, 1 at the top of the layer.
float body(vec3 p, float h, vec3 w) {
    float y = (h-w.z)/w.y;
    if (w.x <= 0.0 || y <= 0.0 || y >= 1.0) return 0.0;
    vec4 n = am_noise(vec3(p.x*(17.0*TURN),p.z*(17.0*TURN),p.y*(1.0/470.0)));
    float lumps = n.r*0.46+n.g*0.36+n.b*0.18;
    float dome = sqrt(1.0-y)*smoothstep(0.0,0.11,h-w.z);
    float edge = 1.0-(0.90+0.26*am_weather.x)*w.x*dome;
    return remap(lumps,edge,edge+0.44);
}

// Round cells push out of the rim, large ones with smaller ones on them.
float billows(vec3 p, float d) {
    vec4 n = am_noise(vec3(p.x*(43.0*TURN),p.z*(43.0*TURN),p.y*(1.0/178.0)-am_time.x*(4.0/3600.0)));
    return remap(d,0.90-n.g*0.52-n.b*0.36-n.a*0.24,0.86);
}
// Near clouds get a second, finer bite.
float froth(vec3 p, float d, float keen) {
    vec4 f = am_noise(vec3(p.z*(197.0*TURN),p.x*(197.0*TURN),p.y*(1.0/41.0)-am_time.x*(11.0/3600.0)));
    return remap(d,(1.0-f.g*0.48-f.b*0.32-f.a*0.20)*0.74*keen*(1.0-1.6667*d),1.0);
}

// Water throws light forward: a narrow lobe for the silver rim, a wide one for the rest.
float lobe(float mu, float g) { float k = 1.0+g*g-2.0*g*mu; return (1.0-g*g)/(k*sqrt(k)); }

// What stands in one direction. x: light of the sun, y: light of the sky, z: how much it covers, w: how far away it is.
// The colors come later (cloudColor), so that these four numbers can be kept from frame to frame.
vec4 cloudMarch(vec3 dir, int steps, float shift, float reach) {
    float y = am_camera.y;
    float up = abs(dir.y) > 0.0005 ? dir.y : (dir.y >= 0.0 ? 0.0005 : -0.0005);
    vec2 limits = (vec2(BASE,TOP)-y)/up;
    float start = max(0.0,min(limits.x,limits.y));
    float end = min(min(7600.0,reach),max(limits.x,limits.y));
    if (start >= end) return vec4(0.0,0.0,0.0,7600.0);
    vec3 sun = lightDir();
    float mu = dot(dir,sun);
    float phase = mix(min(lobe(mu,0.76)*0.42,3.2)+lobe(mu,0.25)*0.72,lobe(mu,-0.22),0.30);
    float soft = 0.55*lobe(mu,0.35)+0.45;
    vec3 origin = vec3(AM_CLOUD_ORIGIN+wind(),y).xzy;
    float wide = clamp((end-start)/float(steps),11.0,24.0+start*0.013);
    float near = PLAIN ? 26.0 : 11.0;
    float last = min(wide,near+start*0.06), t = start+last*shift;
    float through = 1.0, where = 0.0, weight = 0.0, sunny = 0.0, open = 0.0;
    bool within = false;
    for (int i=0; i<steps*2; ++i) {
        if (t >= end || through < 0.03) break;
        vec3 p = origin+dir*t;
        float h = (p.y-BASE)*(1.0/TALL);
        vec3 w = weatherMap(p.xz);
        float d = body(p,h,w);
        float fine = (PLAIN ? 24.0 : 8.0)+t*0.0065;
        if (d <= 0.0) { within = false; last = max(min(max(wide,t*0.017),near+t*0.06),-85.0*w.x); t += last; continue; }
        if (!within) {
            // Find the edge more closely between the last two steps, so that neighbours enter at the same place.
            within = true;
            float before = t-min(last,max(wide,t*0.017));
            for (int k=0; k<(PLAIN ? 0 : 3); ++k) {
                float middle = 0.5*(before+t);
                vec3 q = origin+dir*middle;
                if (body(q,(q.y-BASE)*(1.0/TALL),weatherMap(q.xz)) > 0.0) t = middle; else before = middle;
            }
            t += fine*0.5*shift;
            continue;
        }
        d = billows(p,d);
        float keen = PLAIN ? 0.0 : 1.0-smoothstep(700.0,2100.0,t);
        if (d > 0.0 && d < 0.6 && keen > 0.0) d = froth(p,d,keen);
        if (d > 0.0) {
            // What the sun's ray has passed on its way here, in growing steps.
            float passed = 0.0, far = PLAIN ? 34.0 : 8.0;
            for (int k=0; k<TAPS; ++k) {
                vec3 q = p+sun*far;
                float hq = (q.y-BASE)*(1.0/TALL);
                if (hq <= 0.0 || hq >= 1.0) break;
                float e = body(q,hq,k < 1 ? w : weatherMap(q.xz));
                if (!PLAIN && k < 2 && e > 0.0) e = billows(q,e);
                passed += e*far;
                far *= 2.2;
            }
            float tau = passed*0.112+d*0.62;
            // Light that has bounced many times goes deeper and forgets its direction.
            float direct = phase*exp(-tau)+0.46*soft*exp(-0.27*tau)+0.22*exp(-0.05*tau);
            float high = sat((h-w.z)/w.y);
            float part = through*(1.0-exp(-d*0.19*fine));
            // In rain the sun is gone; where the base hangs high the cover is thin and lets more light through.
            float cover = 1.0+am_weather.x*(w.z*7.0-0.85);
            sunny += part*direct*cover;
            open += part*(0.34+0.56*high)*mix(1.0,0.62,d)*cover;
            where += part*t; weight += part;
            through -= part;
        }
        t += fine;
    }
    if (weight <= 0.0) return vec4(0.0,0.0,0.0,7600.0);
    float opacity = min((1.0-through)*(1.0/0.97),1.0), fade = 1.0-smoothstep(4200.0,7400.0,start);
    return vec4(vec2(sunny,open)*(fade/0.97),opacity*fade,where/weight);
}

// The colors: premultiplied by how much is covered.
vec4 cloudColor(vec3 dir, vec4 c) {
    if (c.z <= 0.002) return vec4(0.0);
    float glow = goldenHour(), clear = clearSky();
    vec3 sunlit = mix(vec3(0.42,0.53,0.80),mix(vec3(2.80,2.62,2.36),vec3(3.45,1.32,0.48),glow),step(0.0,am_sunDir.y))
                * (smoothstep(0.0,0.10,abs(am_sunDir.y))*(0.10+0.90*clear*clear));
    vec3 above = (skyTop()*0.50+skyLine()*0.36)*(1.0+1.25*am_weather.x);
    vec3 color = sunlit*(c.x*0.325)+above*c.y;
    // The air between takes the color of the horizon.
    float haze = 1.0-exp(-max(c.w-200.0,0.0)*(1.0/3300.0)*HAZE);
    return vec4(mix(color,air(dir)*c.z,haze),c.z);
}

// Smooth between the cells of the volume: the reads of the high clouds are stretched so far that its steps would show.
float calm(vec2 p, float z) {
    p = p*64.0-0.5;
    vec2 f = fract(p);
    p = floor(p)+f*f*(3.0-2.0*f);
    return am_noise(vec3((p+0.5)*(1.0/64.0),z)).r;
}

// Ice, thin and high: a few soft brush strokes that wander with their own wind and slowly change their shape.
float cirrus(vec3 dir) {
    if (dir.y < 0.05) return 0.0;
    float change = am_time.x*(1.0/3600.0);
    vec2 p = AM_CLOUD_ORIGIN+vec2(5.0,1.0)*wind()+dir.xz*((1000.0-am_camera.y)/dir.y);
    float bend = calm(p.yx*TURN,change*2.0);
    vec2 q = p+vec2(0.25,1.0)*(bend-0.5)*1300.0;
    float bank = calm(q*vec2(3.0,4.0)*TURN,0.4+change*5.0);
    float stroke = calm(vec2(q.x*(4.0*TURN),q.y*(15.0*TURN)),0.7+change*9.0);
    float veil = smoothstep(0.60,0.98,bank)*(0.30+0.70*smoothstep(0.30,0.78,stroke));
    return veil*0.34*smoothstep(0.05,0.42,dir.y)*clearSky();
}
vec3 cirrusColor(vec3 dir) {
    float mu = dot(dir,lightDir());
    vec3 sunlit = mix(vec3(0.42,0.53,0.80),mix(vec3(2.60,2.50,2.32),vec3(3.10,1.36,0.62),goldenHour()),step(0.0,am_sunDir.y))
                * smoothstep(0.0,0.10,abs(am_sunDir.y));
    return sunlit*(0.20+0.07*min(lobe(mu,0.55),3.0))+skyTop()*0.30+skyLine()*0.26;
}

// By how much a drop is brighter than the sky behind it.
vec3 rainShine() { return vec3(0.115,0.128,0.148)*(0.30+0.95*dayLight()); }
// The color of a drop. ray: where one looks, open: how much sky it gets.
vec3 dropColor(vec3 ray, float open) { return air(vec3(ray.x,max(ray.y,0.0),ray.z))+rainShine()*(0.30+0.70*open); }
vec3 flakeColor(float open) { return (skyLine()*0.62+skyTop()*0.34)*(0.35+0.65*open)*2.0; }

#endif
// Like film: deep shadows with a cool cast, warm lights with a soft shoulder.
vec3 develop(vec3 c, float edge) {
    vec3 shoulder = 0.88 * c;
    vec3 film = c * (1.054 + shoulder) / (1.0 + c * (0.20 + shoulder));
    film = mix(film, film*film*(3.0-2.0*film), 0.34 * step(0.0,1.0-max(film.r,max(film.g,film.b))) );
    float y = am_luma(film);
    film = mix(vec3(y),film,1.060);
    film += vec3(-0.012,0.001,0.017) * sat(1.0 - 2.6 * y) + vec3(0.018,0.004,-0.014) * smoothstep(0.45,0.95,y);
    return max(film,vec3(0.0)) * (1.0 - 0.46 * edge);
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
            color = mix(color,dropColor(ray,1.0),1.0-exp(-0.55*data.b)); // water is darker than land, on it a drop stands out more
            color = mix(color,flakeColor(1.0),1.0-exp(-data.a));
        }
#endif
    }
#ifdef CINEMA
#if 1
    {
        vec2 uv = gl_FragCoord.xy*am_target.zw;
        vec3 view = am_viewPos(uv,z), ray = unit(mat3(am_viewInv)*am_viewDir(uv));
        float away = z < 1.0 ? length(view) : 1e6;
        if (z >= 1.0 || max(am_camera.y,am_camera.y+ray.y*away) > BASE) {
            vec4 seen = texture(colortex8, uv);
            // Land that reaches into the clouds hides what lies behind it.
            if (z < 1.0) seen.xyz *= smoothstep(-40.0,40.0,away-seen.w);
            vec4 cloud = cloudColor(ray,seen);
            if (z >= 1.0) {
                // Raindrops leave no depth. Where the sky is brighter than bare, one falls, in front of the clouds.
                vec3 bare = color, shine = rainShine();
                color = mix(color,cirrusColor(ray),cirrus(ray));
                color = color*(1.0-cloud.a)+cloud.rgb;
                if (am_weather.x > 0.0) {
                    float drop = sat(dot(bare-air(ray),shine)/dot(shine,shine))*am_weather.x;
                    color = mix(color,bare,drop);
                }
            } else color = color*(1.0-cloud.a)+cloud.rgb;
        }
    }
#endif
#if !defined(AM_LOCAL_LIGHTS) && !defined(AM_WATER_MASK)
    if (data.x > 0.04 && data.w < 0.01) {
        vec4 lamp = vec4(0.0);
        float weight = lamp.a*data.x*(1.0-0.87*data.y*dayLight());
        color *= mix(vec3(1.0),sqrt(0.16 + lamp.rgb*vec3(1.07,1.92,3.56)),sat(weight*LAMP_STRENGTH));
    }
#endif
#endif
    vec4 veil = texture(colortex9, gl_FragCoord.xy*am_target.zw);
#if 0
    {
        vec2 uv = gl_FragCoord.xy*am_target.zw, step_ = 1.0/vec2(vec2(1.0));
        vec2 side = vec2(1.0,-1.0);
        color += 0.25*(vec4(0.0).rgb+vec4(0.0).rgb+vec4(0.0).rgb+vec4(0.0).rgb);
    }
#endif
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
