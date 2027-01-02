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


// How much of the waves is finer than a pixel here. The glint is as much wider and weaker for it, so nothing of it flickers.
float unseen = 0.0;
// Seen from high above: 1, close by or flat over the sea: 0.
float above = 0.0;

// One wave: how steep it is here. n: how often it fits into 256 blocks each way, so the pattern has no seam and stays exact far from the middle of the world.
// The longer a wave, the faster it runs, as on real water. Crests are sharper than the hollows between them.
vec2 wave(vec2 p, vec2 n, float steep, float bend, float foot) {
    float k = length(n)*(6.2831853/256.0);
    // The clock begins again after an hour, and no wave may jump then.
    float pace = floor(sqrt(5.76*k)*572.957795+0.5)*(1.0/572.957795);
    float phase = dot(n,p)*(6.2831853/256.0)-am_time.x*pace+bend;
    float keep = 1.0-smoothstep(0.5,2.2,foot*k);
    unseen += steep*steep*(1.0-keep*keep)*0.12;
    return normalize(n)*(steep*keep*cos(phase)*exp(sin(phase)-0.6));
}

vec2 ripples(vec3 pos, float d) {
    vec2 p = fract((pos.xz+am_camera.xz)*(1.0/256.0))*256.0, plane = (pos.xz+am_camera.xz)*(62.0/1024.0);
    // So many blocks lie in a pixel, lengthwise.
    float foot = d*0.0016/max(abs(pos.y)/max(d,0.01),0.04), t = am_time.x*(62.0/3600.0);
    // Small ripples in two layers that run through each other, somewhat less than a block in a second. Round between the texels, so the light on them has no corners.
    vec2 a = roundField(plane*vec2(50.0,25.0)+vec2(126.0,-79.0)*t).rg;
    vec2 b = roundField(plane.yx*16.0-vec2(49.0,71.0)*t).gb;
    vec2 e = roundField(plane.yx*vec2(8.7,6.1)+vec2(-42.0,30.0)*t).rg;
    vec4 slow = roundField(plane*1.3+vec2(3.0,-2.0)*t);
    // Close by the finest ones, a hand wide: they break the light of the sun into many small ones. Farther away nobody sees those: there the same look-up gives patches of a few blocks, bent so that they lie in no rows.
    bool high = d > 25.0;
    vec2 f = roundField(vec2(plane.x+plane.y,plane.y-plane.x)*(high ? vec2(4.7,3.5) : vec2(71.0,58.0))+(high ? slow.rg*1.4+vec2(-30.0,34.0)*t : vec2(-119.0,138.0)*t)).gb-0.5;
    float fine = 1.0-smoothstep(5.0,25.0,d);
    float near = 1.0-smoothstep(20.0,100.0,d), bend = slow.r*6.0, turn = slow.g*6.0;
#ifdef CINEMA
    // Gusts roughen some places more than others, and a swell goes below it all.
    float wind = 1.0+0.9*am_weather.x;
    vec2 chop = ((a-0.5)*(0.050+0.085*slow.b)+(b-0.5)*(0.066+0.110*slow.b)+(e-0.5)*0.080)*wind*near+f*(0.150*fine*(0.6+0.8*slow.b));
    vec2 swell = wave(p,vec2(11.0,7.0),0.026,bend*0.5,foot)+wave(p,vec2(-9.0,21.0),0.026,turn*0.6,foot)+wave(p,vec2(33.0,-16.0),0.026,bend,foot)+wave(p,vec2(41.0,49.0),0.024,turn,foot);
#else
    float wind = 1.0+0.7*am_weather.x;
    vec2 chop = ((a-0.5)*0.074+(b-0.5)*0.098+(e-0.5)*0.060)*wind*near+f*(0.125*fine);
    vec2 swell = wave(p,vec2(11.0,7.0),0.017,bend*0.5,foot)+wave(p,vec2(-9.0,21.0),0.018,turn*0.6,foot)+wave(p,vec2(33.0,-16.0),0.019,bend,foot)+wave(p,vec2(41.0,49.0),0.018,turn,foot);
#endif
    // From high above the long waves would lie in the light of the sun as a pattern of crossing lines. They fade out, what they do to the light stays, and wide uneven patches take their place.
    above = smoothstep(22.0,85.0,d)*smoothstep(0.10,0.38,abs(pos.y)/max(d,0.01));
    unseen += 0.0035*(1.0-near)+0.0016*(1.0-fine)+0.0190*above;
    return chop+swell*wind*(1.0-above)+((slow.ba-0.5)*0.030+f*0.026+(e-0.5)*0.010)*above;
}

vec3 aquatic(float column) {
    float depth = 1.0-exp2(-max(column,0.0)*(0.175/WATER_CLARITY));
#ifdef CINEMA
    return mix(vec3(0.060,0.100,0.098),vec3(0.021,0.053,0.066),depth)*(1.0-0.42*am_weather.x);
#else
    return mix(vec3(0.093,0.666,0.804),vec3(0.035,0.259,0.514),depth);
#endif
}

// The sun on rough water: a soft patch of light with a bright heart. x: how far the mirrored ray misses it.
vec3 waterGlint(vec3 reflected) {
    float x = max(1.0-dot(reflected,lightDir()),0.0);
    float narrow = 0.0020+unseen*0.5, wide = 0.024+unseen;
    float spark = sq(narrow/(narrow+x))*sqrt(0.0020/narrow)*(1.0-0.35*above), around = sq(wide/(wide+x));
#ifdef CINEMA
    return mix(vec3(0.30,0.42,0.62),vec3(1.0,0.88,0.66),dayLight())*(1.70*spark+0.13*around)*clearSky();
#else
    return mix(vec3(0.34,0.58,0.96),vec3(1.0,0.80,0.47),dayLight())*(1.50*spark+0.12*around)*clearSky();
#endif
}

float reflectance(vec3 n, vec3 ray) {
    float angle = pow5(1.0-sat(abs(dot(n,ray))));
#ifdef CINEMA
    return 0.046+0.915*angle;
#else
    return 0.161+0.785*angle;
#endif
}

#ifdef CINEMA
#ifdef OWN_CLOUDS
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

// From where to where a ray is in the layer of the clouds, in blocks. Nothing of it: the first is not smaller than the second.
const float FARTHEST = 7600.0;
vec2 cloudSpan(vec3 dir) {
    float up = abs(dir.y) > 0.0005 ? dir.y : (dir.y >= 0.0 ? 0.0005 : -0.0005);
    vec2 limits = (vec2(BASE,TOP)-am_camera.y)/up;
    return vec2(max(0.0,min(limits.x,limits.y)),min(FARTHEST,max(limits.x,limits.y)));
}


// Clouds as banks of water droplets. A map of the weather says where a tower stands and how tall it grows, a volume
// of noise gives it its lumps, and the light is worked out from the droplets the sun's rays have passed.
const int TAPS = 4;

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
// The colors come later (cloudColor), so that these four numbers can be kept from frame to frame. The distance is counted in thousands of blocks and times z,
// so all four fade together and may be mixed.
vec4 cloudMarch(vec3 dir, int steps, float shift) {
    float y = am_camera.y;
    vec2 span = cloudSpan(dir);
    float start = span.x, end = span.y;
    if (start >= end) return vec4(0.0);
    vec3 sun = lightDir();
    float mu = dot(dir,sun);
    float phase = mix(min(lobe(mu,0.76)*0.42,3.2)+lobe(mu,0.25)*0.72,lobe(mu,-0.22),0.30);
    float soft = 0.55*lobe(mu,0.35)+0.45;
    vec3 origin = vec3(AM_CLOUD_ORIGIN+wind(),y).xzy;
    float wide = clamp((end-start)/float(steps),11.0,24.0+start*0.013);
    float last = min(wide,11.0+start*0.06), t = start+last*shift;
    float through = 1.0, where = 0.0, weight = 0.0, sunny = 0.0, open = 0.0;
    bool within = false;
    for (int i=0; i<96; ++i) {
        if (t >= end || through < 0.03) break;
        vec3 p = origin+dir*t;
        float h = (p.y-BASE)*(1.0/TALL);
        vec3 w = weatherMap(p.xz);
        float d = body(p,h,w);
        float fine = min(2.5+t*0.04,8.0+t*0.0065);
        if (d <= 0.0) { within = false; last = max(min(max(wide,t*0.017),11.0+t*0.06),-85.0*w.x); t += last; continue; }
        if (!within) {
            // Find the edge more closely between the last two steps, so that neighbours enter at the same place.
            within = true;
            float before = max(start,t-min(last,max(wide,t*0.017)));
            for (int k=0; k<3; ++k) {
                float middle = 0.5*(before+t);
                vec3 q = origin+dir*middle;
                if (body(q,(q.y-BASE)*(1.0/TALL),weatherMap(q.xz)) > 0.0) t = middle; else before = middle;
            }
            t += fine*0.5*shift;
            continue;
        }
        d = billows(p,d);
        float keen = 1.0-smoothstep(900.0,2800.0,t);
        if (d > 0.0 && d < 0.6 && keen > 0.0) d = froth(p,d,keen);
        if (d > 0.0) {
            // What the sun's ray has passed on its way here, in growing steps.
            float passed = 0.0, far = 8.0;
            for (int k=0; k<TAPS; ++k) {
                vec3 q = p+sun*far;
                float hq = (q.y-BASE)*(1.0/TALL);
                if (hq <= 0.0 || hq >= 1.0) break;
                float e = body(q,hq,k < 1 ? w : weatherMap(q.xz));
                if (k < 2 && e > 0.0) e = billows(q,e);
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
    if (weight <= 0.0) return vec4(0.0);
    float opacity = min((1.0-through)*(1.0/0.97),1.0), fade = 1.0-smoothstep(4200.0,7400.0,start);
    opacity *= fade;
    return vec4(vec2(sunny,open)*(fade/0.97),opacity,opacity*(where/weight)*0.001);
}

// How much of it stands in front of something that is so far away. Light gets into a cloud by some ten blocks, and a mountain disappears in it just as softly.
// Inside of one the fog begins right at the eye.
float cloudBefore(vec4 c, float away) {
    float middle = c.w/max(c.z,1e-4)*1000.0;
    float y = am_camera.y, h = (y-BASE)*(1.0/TALL), fog = 0.0;
    if (h > 0.0 && h < 1.0) fog = sat(2.0*body(vec3(AM_CLOUD_ORIGIN+wind(),y).xzy,h,weatherMap(AM_CLOUD_ORIGIN+wind())));
    float soft = mix(min(62.0+middle*0.045,middle),middle,fog);
    // Only the distance to the middle of a cloud is known. So it holds back: at a wall in its middle little of it is seen, and all of it only in front of what lies well behind it.
    // Else pieces of it would stick to every cliff it touches.
    float shown = smoothstep(-0.55,1.60,(away-middle)/max(soft,1.0));
    return mix(shown,1.0-exp(-max(away-(middle-soft),0.0)/max(soft,1.0)*1.35),fog);
}

// The colors: premultiplied by how much is covered.
vec4 cloudColor(vec3 dir, vec4 c) {
    if (c.z <= 0.002) return vec4(0.0);
    float glow = goldenHour(), clear = clearSky();
    vec3 sunlit = mix(vec3(0.42,0.53,0.80),mix(vec3(2.56,2.46,2.30),vec3(3.00,1.36,0.62),glow),step(0.0,am_sunDir.y))
                * (smoothstep(0.0,0.10,abs(am_sunDir.y))*(0.10+0.90*clear*clear));
    vec3 above = (skyTop()*0.50+skyLine()*0.36)*(1.0+1.25*am_weather.x);
    vec3 color = sunlit*(c.x*0.325)+above*c.y;
    // The air between takes the color of the horizon.
    float haze = 1.0-exp(-max(c.w/c.z*1000.0-200.0,0.0)*(1.0/3300.0)*HAZE);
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
    vec3 sunlit = mix(vec3(0.42,0.53,0.80),mix(vec3(2.10,2.06,1.98),vec3(2.70,1.34,0.72),goldenHour()),step(0.0,am_sunDir.y))
                * smoothstep(0.0,0.10,abs(am_sunDir.y));
    return sunlit*(0.20+0.07*min(lobe(mu,0.55),3.0))+skyTop()*0.30+skyLine()*0.26;
}

#ifdef OWN_CLOUDS
// Between the texels, without those nobody has looked at because land is in front of them.
vec4 cloudsAt(vec2 uv) {
    vec4 c = texture(colortex8, uv);
    if (c.w >= 0.0) return c;
    vec2 size = vec2(vec2(textureSize(colortex8, 0))), p = uv*size-0.5, f = fract(p);
    ivec2 b = ivec2(floor(p)), most = ivec2(size)-1;
    vec4 sum = vec4(0.0); float all_ = 0.0;
    for (int i=0; i<4; ++i) {
        ivec2 o = ivec2(i&1,i>>1);
        vec4 v = texelFetch(colortex8, clamp(b+o,ivec2(0),most), 0);
        float w = v.w < 0.0 ? 0.0 : (o.x == 1 ? f.x : 1.0-f.x)*(o.y == 1 ? f.y : 1.0-f.y)+0.001;
        sum += v*w; all_ += w;
    }
    return all_ > 0.0 ? sum/all_ : vec4(0.0);
}

// The clouds in front of this pixel, in color. Land that reaches into them fades into them.
vec4 cloudsHere(vec2 uv, float z, vec3 ray) {
    vec4 seen = cloudsAt(uv);
    if (seen.z <= 0.002) return vec4(0.0);
    if (z < 1.0) seen *= cloudBefore(seen,length(am_viewPos(uv,z)));
    return cloudColor(ray,seen);
}
#endif

#endif
// By how much a drop is brighter than the sky behind it.
vec3 rainShine() { return vec3(0.115,0.128,0.148)*(0.30+0.95*dayLight()); }
// The color of a drop. ray: where one looks, open: how much sky it gets.
vec3 dropColor(vec3 ray, float open) { return air(vec3(ray.x,max(ray.y,0.0),ray.z))+rainShine()*(0.30+0.70*open); }
vec3 flakeColor(float open) { return (skyLine()*0.62+skyTop()*0.34)*(0.35+0.65*open)*2.0; }

#endif
// Like a film camera on a real day: deep shadows, lights with a soft shoulder, and no more color than there is.
vec3 develop(vec3 c, float edge) {
    vec3 shoulder = 0.88 * c;
    vec3 film = c * (1.054 + shoulder) / (1.0 + c * (0.20 + shoulder));
    film = mix(film, film*film*(3.0-2.0*film), 0.40 * step(0.0,1.0-max(film.r,max(film.g,film.b))) );
    float y = am_luma(film);
    film = mix(vec3(y),film,0.920);
    film += vec3(-0.006,0.000,0.006) * sat(1.0 - 2.6 * y) + vec3(0.010,0.004,-0.010) * smoothstep(0.45,0.95,y);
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
#ifdef CINEMA
    // At the shore one sees the ground, farther out only the sky in it. Red goes first, and what hangs in the water takes the blue.
    // It is murky: three blocks down the ground is gone.
    float murk = 1.0-exp2(-column*(0.46/WATER_CLARITY));
    float alpha = sat(0.10+0.88*murk+0.72*gloss+mist);
    behind *= exp2(-min(column,40.0)*vec3(0.34,0.185,0.170));
#else
    float alpha = sat(0.23+0.63*depth+0.58*gloss+mist);
#endif
    return mix(behind,mix(water,skyLine(),mist),alpha);
}

#ifdef AM_WATER_MASK
// Nothing of the world is so near: it is the hand.
const float HAND = 0.5626;
// Water behind a block of glass or ice in the hand. Where exactly its surface lies is not known any more, so it is the one over the ground that is seen there.
vec3 waterBehind(vec3 behind, vec4 data) {
    vec2 uv = gl_FragCoord.xy*am_target.zw;
    vec3 view = am_viewPos(uv,min(texelFetch(depthtex1, ivec2(gl_FragCoord.xy), 0).rrrr.r,0.99999));
    float d = max(length(view),0.01);
    vec3 pos = mat3(am_viewInv)*view, ray = pos/d;
    vec2 slope = ripples(pos,d);
    vec3 n = unit(vec3(slope.x,1.0,slope.y)), reflected = reflect(ray,n);
    reflected.y = abs(reflected.y);
    float exposure = sat(data.g*data.g+0.042);
    vec3 water = mix(aquatic(4.0)*(0.395+0.605*dayLight()),air(reflected),reflectance(n,ray))*exposure+waterGlint(reflected)*exposure;
    return mix(behind,water,0.88);
}
#endif

vec4 am_run_0() {
    vec3 color = texelFetch(colortex0, ivec2(gl_FragCoord.xy), 0).rgb;
    float z = texelFetch(depthtex0, ivec2(gl_FragCoord.xy), 0).rrrr.r;
    vec4 data = texelFetch(colortex2, ivec2(gl_FragCoord.xy), 0);
#ifdef AM_WATER_MASK
    bool wet = data.g > (0.5/255.0);
#ifndef OWN_CLOUDS
    // From above, Minecraft draws its clouds after the water, and what they cover is no water any more.
    if (wet && z < 1.0 && am_camera.y > 128.0) {
        // Since 1.8 they have a far plane four times as far, so their depth means another distance.
        vec2 uv = gl_FragCoord.xy*am_target.zw;
        float below = am_playerPos(uv,z).y, off = 1.0/max(1.0-0.75*am_linearDepth(z)*(am_proj[2].z+1.0)/am_proj[3].z,0.05);
        vec2 height = am_camera.y+below*vec2(1.0,off);
        if (any(lessThan(abs(height-129.7),vec2(4.5)))) wet = false;
    }
#endif
    float front = 1.0 - (round(data.b*65535.0) + data.a) / 65536.0;
if (wet) z = min(z, 1.0 - (round(data.b*65535.0) + data.a) / 65536.0);

    data.g = max(0.0, (data.g*255.0-1.0)/254.0);
#else
    bool wet = abs(data.b-1.0/255.0)<0.0018;
#endif
#ifdef AM_WATER_MASK
    if (wet && z < HAND) {
        if (am_weather.w < 0.5) color = mix(color,waterBehind(color,data),1.0-sat(data.b));
    } else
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
#ifdef OWN_CLOUDS
    {
        vec2 uv = gl_FragCoord.xy*am_target.zw;
        vec3 ray = unit(mat3(am_viewInv)*am_viewDir(uv));
        {
            vec4 cloud = cloudsHere(uv,min(z,front),ray);
            if (min(z,front) >= 1.0) {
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
#ifdef CINEMA
    veil.rgb *= 0.62;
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
        vec3 bright = vec3(0.030,0.150,0.168);
#endif
        vec3 water = mix(vec3(0.012,0.034,0.046),bright,(0.25+0.75*day)*(0.29+0.71*sky));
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
