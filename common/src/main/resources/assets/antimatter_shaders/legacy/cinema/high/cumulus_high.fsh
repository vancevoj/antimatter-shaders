#version 330 core
#define AM_LEVEL 2
#define AM_FRAGMENT 1
uniform int frameCounter;
#define am_frameIndex frameCounter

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
#define am_target vec4(max(vec2(1.0),floor(vec2(viewWidth,viewHeight)*0.375+0.5)),1.0/max(vec2(1.0),floor(vec2(viewWidth,viewHeight)*0.375+0.5)))
#define am_reset 0.0
uniform sampler2D depthtex0;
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

// The clouds have a picture of their own, three quarters as wide as the world's on High and half as wide below. Four frames fill it.
vec2 cloudGrid() { return max(vec2(1.0),floor(am_screen.xy*(AM_LEVEL >= 2 ? 0.75 : 0.5)+0.5)); }
int frame() { return am_frameIndex; }
// Across from the one before in every frame.
ivec2 turn() { int i = frame()&3; return ivec2((i+1)>>1&1,i&1); }
vec3 skyRay(vec2 uv) { return unit(mat3(am_viewInv)*(am_projInv*vec4(uv*2.0-1.0,1.0,1.0)).xyz); }

// One of four texels of the clouds in every frame. The next pass puts them together. Land plays no part in it: how much of a cloud stands in front of
// a mountain is decided for every pixel of the screen at the end, so what is behind the mountain is known when it comes into view.
vec4 am_run_0() {
    if (!openWorld()) return vec4(0.0); // no clouds in the Nether and in the End
    ivec2 texel = ivec2(gl_FragCoord.xy);
    vec2 uv = (vec2(texel*2+turn())+0.5)/cloudGrid();
    vec3 ray = skyRay(uv);
    vec2 span = cloudSpan(ray);
    if (span.x >= span.y) return vec4(0.0);
    // Nothing to do where land covers the whole neighborhood and lies nearer than the clouds begin.
    float z = 0.0;
    for (int i=0; i<9 && z<1.0; ++i) {
        vec2 at = uv+vec2(i%3-1,i/3-1)*vec2(0.045,0.08);
        z = max(z,texelFetch(depthtex0, ivec2(clamp(at,vec2(0.0),vec2(0.9999))*am_screen.xy), 0).rrrr.r);
    }
    if (z < 1.0) {
        vec4 far = am_projInv*vec4(vec3(uv,z)*2.0-1.0,1.0);
        if (length(far.xyz/max(far.w,1e-7)) < span.x) return vec4(0.0,0.0,0.0,-1.0);
    }
    // Every texel starts its steps at another place, and at another one the next time around.
    float shift = fract(dot(vec2(texel),vec2(0.7548777,0.5698403))+float((frame()/4)%64)*0.6180340);
    return cloudMarch(ray,AM_LEVEL >= 2 ? 40 : 30,shift);
}

layout(location = 0) out vec4 am_out;
void main() {
    am_uv = gl_FragCoord.xy * am_target.zw;
    am_out = am_run_0();
}
