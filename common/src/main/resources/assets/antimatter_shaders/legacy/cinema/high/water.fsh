#version 330 core
#define AM_GBUFFERS 1
#define AM_EXT 1
#define AM_ROLE 2
#define AM_WRITE_MATERIAL 1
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
uniform vec4 am_shadowInfo;
uniform sampler2DShadow nativeShadows;
#define am_lampTint(pos,normal,warm) (warm)
uniform sampler3D nativeNoise;
#define am_noise(p) textureLod(nativeNoise,p,0.0)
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
uniform sampler2D gtexture;
uniform float fogStart, fogEnd;
uniform int heldItemId, heldItemId2, heldBlockLightValue, heldBlockLightValue2;
in vec4 am_vColor;
in vec4 am_vLight;
in vec2 am_vUv, am_vLm;
in vec3 am_vPos;
flat in int am_vBlockId;
in float am_vEmission;
flat in float am_vBeyond;
struct AmSurface {
    vec4 albedo, tint, lightmap;
    vec2 light;
    vec3 pos, normal;
    float dist;
    int role;
    float emission;
    vec4 vary;
    float grain;
    vec2 uv;
    int id, blockId;
    float vertexEmission;
    float beyond;
};
vec4 am_vanillaFog(vec4 c,float d) {
    float f = smoothstep(fogStart, max(fogEnd,fogStart+0.001),d);
    return vec4(mix(c.rgb,am_fogColor.rgb,f),c.a);
}
layout(location=0) out vec4 am_color;
#ifdef AM_WRITE_MATERIAL
layout(location=1) out vec4 am_material;
#endif
// The colors of the texture as one screen pixel sees them. Read raw, a texel hardly wider than a pixel jumps to and fro with every
// small movement, on leaves most of all. Where an edge between texels runs through the pixel, four places in it are looked at.
// Which texels are holes is not smoothed, so the outline stays as it is.
vec4 am_texel(vec2 uv) {
    vec2 size = vec2(textureSize(gtexture,0)), p = uv*size, dx = dFdx(p), dy = dFdy(p);
    float lod = 0.5*log2(max(max(dot(dx,dx),dot(dy,dy)),1e-8));
    vec4 mid = texture(gtexture,uv);
    vec2 span = 0.5*(abs(dx)+abs(dy)), edge = 0.5-abs(fract(p)-0.5);
    if (lod > 2.0 || all(greaterThan(edge,span))) return mid;
    float level = max(lod-0.5,0.0);
    // never beyond the sixteen texels the place lies in: the next ones belong to another block
    vec2 low = floor(p/16.0)*16.0+0.03, high = low+15.94;
    vec4 sum = vec4(mid.rgb*mid.a,mid.a)*0.5;
    vec2 a = 0.375*dx+0.125*dy, b = -0.125*dx+0.375*dy;
    vec4 t = textureLod(gtexture,clamp(p+a,low,high)/size,level); sum += vec4(t.rgb*t.a,t.a);
    t = textureLod(gtexture,clamp(p-a,low,high)/size,level); sum += vec4(t.rgb*t.a,t.a);
    t = textureLod(gtexture,clamp(p+b,low,high)/size,level); sum += vec4(t.rgb*t.a,t.a);
    t = textureLod(gtexture,clamp(p-b,low,high)/size,level); sum += vec4(t.rgb*t.a,t.a);
    return sum.a > 0.01 ? vec4(sum.rgb/sum.a,mid.a) : mid;
}
float am_shadow(vec3 pos, vec3 normal, float spread) {
    float stepSize = am_shadowInfo.y;
    vec3 location = pos + normal * max(.035, am_shadowInfo.z * stepSize);
    vec3 q = (am_shadowMatrix * vec4(location, 1.)).xyz * .5 + .5;
    if (any(lessThan(q, vec3(.002))) || any(greaterThan(q, vec3(.998)))) return 1.;
    q.z -= .00018;
    vec2 sampleStep = max(.5, spread * .44) * stepSize * vec2(1., -1.);
    return .25 * (texture(nativeShadows, q + vec3(sampleStep.xx, 0.)) +
            texture(nativeShadows, q + vec3(sampleStep.xy, 0.)) +
            texture(nativeShadows, q + vec3(sampleStep.yx, 0.)) +
            texture(nativeShadows, q + vec3(sampleStep.yy, 0.)));
}
vec3 am_sunGlass(vec3 pos) { return vec3(1.0); }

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

// The clouds throw their shadows on the land, and those wander with them.
float underClouds(vec3 pos) {
    vec3 l = lightDir();
    if (am_state.x == 0 || l.y < 0.10) return 1.0;
    float y = am_camera.y+pos.y;
    vec2 p = AM_CLOUD_ORIGIN+wind()+pos.xz+l.xz*(max(BASE+24.0-y,0.0)/l.y);
    float firm = weatherMap(p).x;
    // A mountain that reaches into the clouds has less and less of them above it.
    return 1.0-0.72*smoothstep(0.02,0.62,firm)*smoothstep(0.10,0.34,l.y)*(1.0-smoothstep(BASE-10.0,BASE+90.0,y));
}
#endif

// Shade in squares: every place on a face looks at the sun from the middle of its square, and a block has SHADOW_GRID of them along each edge.
// What moves keeps smooth shade, the squares would crawl over it.
vec3 onGrid(vec3 pos, vec3 normal) {
#if defined(SHADOW_GRID) && !defined(AM_FIGURE)
    vec3 w = (pos+am_camera.xyz)*float(SHADOW_GRID), d = (floor(w)+0.5-w)/float(SHADOW_GRID);
    return pos+d-normal*dot(d,normal);
#else
    return pos;
#endif
}

// Only a real geometric surface is a shadow receiver. The native map
// follows world positions, including the player's current pose.
float sunVisibility(vec3 pos, vec3 normal, float reach, float skylight, bool leaf) {
    float open = smoothstep(0.69,0.985,skylight);
    float end = am_shadowInfo.z;
    if (am_shadowInfo.x < 0.5 || reach >= end || skylight < 0.16) return open;
    float fade = smoothstep(0.70*end,end,reach);
#ifdef VIVID
    const float softness = 0.4;
#else
    float softness = SOFTNESS;
#endif
    float soft = softness + 0.12 * smoothstep(5.0,30.0,reach);
    // The holes of leaves are finer than the sun map. On leaves themselves they would be grain that jumps whenever the sun moves on,
    // so these look at the map a little ahead, wider, and only for the large shapes.
    if (leaf) return mix(0.40+0.60*am_shadow(pos+lightDir()*0.85,normal,2.6),open,max(fade,0.18));
    float visibility = am_shadow(pos,normal,soft);
    return mix(visibility,open,fade);
}

vec3 sceneFog(vec3 color, vec3 pos, float distanceToEye) {
    if (am_weather.w > 0.5) return color;
    float low = 1.0 - smoothstep(60.0,170.0,am_camera.y + pos.y * 0.52);
#ifdef CINEMA
    float density = 0.00230 + 0.00310*low + 0.0034*goldenHour() + 0.0020*am_weather.x;
#else
    float density = 0.00165 + 0.00210*low + 0.0020*goldenHour() + 0.0024*am_weather.x;
#endif
    density += (1.0-dayLight()) * (1.0-goldenHour()) * 0.00165;
    float path = min(distanceToEye,100.0) + max(distanceToEye-100.0,0.0)*0.26;
    float fog = 1.0 - exp2(-max(0.0,path-3.0)*density*HAZE);
    float range = max(1.0,am_cameraDelta.w);
    float horizon = smoothstep(0.63*range,0.988*range,length(pos.xz));
    return mix(color,air(unit(pos)),fog + (1.0-fog)*horizon);
}

vec3 illuminated(AmSurface s, vec3 albedo, int id) {
    float sky = s.light.y;
    float lamp = s.light.x;
    float amount = sq(lamp) * (0.46 + 1.86*lamp);
    vec3 tint = vec3(1.0,0.54,0.226);
#ifdef CINEMA
    tint = vec3(1.0,0.585,0.290);
#endif
    if (lamp > 0.01) tint = am_lampTint(s.pos,s.normal,tint);
#ifdef CINEMA
    vec3 indoor = vec3(0.034,0.037,0.047);
#else
    vec3 indoor = vec3(0.048,0.058,0.086);
#endif
    if (openWorld()) amount *= 1.0-0.81*dayLight()*smoothstep(0.05,0.86,sky);
#ifdef CINEMA
    // What a camera sees: grass and leaves are olive and not neon, whatever block they are, and everything else has a little less color than in a painting.
    float green = sat((albedo.g-max(albedo.r,albedo.b))*6.0);
    albedo = mix(vec3(am_luma(albedo)),albedo,mix(0.90,0.64,green))*mix(vec3(1.0),vec3(0.80,0.79,0.72),green);
#endif
    vec3 energy = indoor + amount*tint;
#ifdef AM_HELD_LIGHT
    if (max(heldBlockLightValue,heldBlockLightValue2) > 0 && s.dist < 11.0) {
        float r2 = dot(s.pos,s.pos);
        energy += am_frame(ivec2(4,63)).rgb * (1.77*sq(1.0-r2/121.0)/(1.0+r2*0.18));
    }
#endif
    if (!openWorld()) {
        vec3 ambient = max(s.lightmap.rgb,vec3(0.45,0.35,0.48));
        energy += sq(0.86 + 0.14*s.normal.y)*ambient + am_fogColor.rgb*0.25;
    } else {
        vec3 l = lightDir();
        float nl = dot(s.normal,l);
        bool leaf = id >= 2 && id <= 4;
        // Near, light goes through leaves from all sides. Far away a crown is a body with a lit and a dark side, and darker for its depth.
        float body = leaf ? max(s.beyond,smoothstep(60.0,150.0,s.dist)) : 0.0;
        float plain = 0.74 + 0.26*s.normal.y - 0.097*abs(s.normal.x);
        if (body > 0.0) {
            vec3 spot = floor(s.pos+am_camera.xyz-s.normal*0.02);
            float leafy = fract(sin(dot(mod(spot,vec3(64.0)),vec3(12.9898,78.233,37.719)))*43758.5453);
            albedo *= 1.0-body*(0.20+0.26*leafy*(1.0-smoothstep(260.0,900.0,s.dist)));
        }
        float hemi = leaf ? mix(0.94,plain*0.92,body) : plain;
        energy += shadeTint() * (sky*sky*hemi);
#ifdef VIVID
        energy += vec3(0.069,0.052,0.021)*sky*dayLight()*(1.0-max(s.normal.y,0.0));
#endif
        float penetration = leaf ? pow4(sat(dot(unit(s.pos),l))) : 0.0;
        float incidence = leaf ? mix(0.43 + 0.27*abs(nl) + 0.40*penetration,max(nl,0.0)*0.95,body) : max(nl,0.0);
        if (sky > 0.15 && incidence > 0.0 && clearSky() > 0.02) {
            vec3 n = nl < 0.0 ? -s.normal : s.normal;
            float lit = 1.0;
#ifdef OWN_CLOUDS
            lit = underClouds(s.pos);
#endif
            vec3 place = onGrid(s.pos,s.normal);
            lit *= sunVisibility(place,n,s.dist,sky,id==2)*smoothstep(0.15,0.87,sky);
            vec3 sun = sunTint();
            if (s.dist < am_shadowInfo.z && lit > 0.02) sun *= am_sunGlass(place+n*0.03);
            energy += sun * (incidence*lit);
            if (leaf) {
                float through = sat(1.42 - 1.42*am_luma(albedo)) * (id==2 ? 1.0 : 0.43) * (1.0-body);
#ifdef CINEMA
                through *= 0.52;
#endif
                energy += sun*vec3(1.20,0.89,0.39)*through*(0.12+0.72*penetration)*(0.78*sky*sky+0.22*lit);
            }
            if (id == 5 || id == 6 || id == 9) {
                vec3 reflected = reflect(unit(s.pos),n);
                float gloss = 0.11 + 0.40*pow5(1.0-sat(dot(reflected,n)));
                albedo = mix(albedo,air(reflected),sky*gloss);
                albedo += sun*lit*pow4(pow4(pow4(sat(dot(reflected,l)))))*0.43;
            }
        }
        if (am_weather.z > 0.05 && sky > 0.72 && s.normal.y > 0.95 && !leaf && id != 7) {
            float wet = smoothstep(0.72,0.99,sky)*am_weather.z;
            float pond = field((s.pos.xz + am_camera.xz)*(496.0/1024.0)).y;
            float shine = pow5(1.0-sat(-unit(s.pos).y));
            albedo *= 1.0 - 0.22*wet;
            // Wet ground is darker, with a little of the sky in its puddles.
#ifdef CINEMA
            albedo += skyLine()*wet*(0.012+(0.05+0.34*shine)*smoothstep(0.40,0.68,pond));
#else
            albedo += skyLine()*wet*(0.022+(0.06+0.26*shine)*smoothstep(0.32,0.65,pond));
#endif
        }
    }
#ifdef AM_FIGURE
    // Wool and feathers keep their pattern: bright light on something white rolls off before it burns out.
#ifdef CINEMA
    energy = energy/(1.0+0.42*energy)*0.86;
#else
    energy = energy/(1.0+0.30*energy)*0.98;
#endif
#endif
    energy = mix(energy,max(energy,vec3(0.92)),sat(am_eye.z));
#ifdef CINEMA
    // More between light and shade than the eye is used to from the game.
    return albedo*exp2(log2(max(energy,vec3(1e-4)))*0.60);
#else
    return albedo*sqrt(max(energy,vec3(0.0)));
#endif
}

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

#if AM_ROLE == AM_TRANSLUCENT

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

#endif

#include "distantWater.glsl"

vec4 shade(inout AmSurface s) {
    int block = s.blockId;
    s.id = 0;
    vec3 c = s.albedo.rgb;
#if AM_ROLE == AM_TRANSLUCENT
    if (block == 1) {
        float light = sat(sq(s.light.y)+0.042);
        vec3 pos = s.pos;
        bool top = s.normal.y > 0.55;
        if (top && am_state.x > 0 && am_weather.w < 0.5 && (s.beyond > 0.5 || acrossShore()))
            return distantWater(s, light);
        // Only open top faces need the depth measurement and reflection pass.
        if (top && s.beyond < 0.5 && am_state.x > 0 && am_weather.w < 0.5) {
            s.id = 1;
            s.emission = 0.0;
#ifdef CINEMA
            return vec4(c*vec3(0.229,0.320,0.305),0.105); // what has less than a tenth is not drawn in these versions
#endif
            return vec4(c*vec3(0.52,0.94,1.0),0.16);
        }
        vec3 n = s.normal;
        if (top) n.xz += ripples(pos,s.dist);
        n = unit(n);
        vec3 ray = unit(pos);
        float gloss = reflectance(n,ray);
        vec3 body = aquatic(4.5)*mix(vec3(1.0),s.tint.rgb,0.21)*(0.395+0.605*dayLight());
        if (am_weather.w > 0.5) return vec4(body + 0.09,0.39+0.34*gloss);
        vec3 reflected = reflect(ray,n);
        vec3 water = mix(body,air(reflected),gloss)*light;
        water += waterGlint(reflected)*light + 0.5*am_lampTint(pos,s.normal,vec3(1.0,0.67,0.318))*pow4(s.light.x);
        // Falling water: the streaks of its picture run down in it, the bright ones as foam.
        if (!top) {
            float foam = smoothstep(0.66,0.90,s.grain);
            water = mix(water*(1.0+5.0*(clamp(s.grain,0.60,0.70)-0.645)),vec3(0.50,0.55,0.57)*light*(0.18+0.82*dayLight()),0.55*foam);
        }
        return vec4(sceneFog(water,pos,s.dist),0.57+0.39*gloss);
    }
#endif
#if AM_ROLE == AM_TRANSLUCENT
    if (block == 6) {
        // Ice on water is milky: what lies below it is only dark, and not to be told apart. The same color has the ice of distant land.
        c = mix(vec3(0.016,0.0,0.176),c,s.albedo.a);
        s.albedo.a = mix(s.albedo.a,1.0,0.86);
    }
#endif
    vec3 color = illuminated(s,c,block);
#if AM_ROLE != AM_TRANSLUCENT
    if (block == 6 && c.b > 0.7 && c.r < 0.47)
#endif
    if (openWorld() && am_weather.w < 0.5) {
        // Glass and ice: the flatter one looks at them, the more sky they show, and the sun glints in them.
        vec3 ray = unit(s.pos), n = s.normal, back = reflect(ray,n);
        float mirror = (0.035+0.80*pow5(1.0-sat(dot(back,n))))*sq(s.light.y);
        float glint = pow4(pow4(pow4(sat(dot(back,lightDir())))))*sunlight()*smoothstep(0.80,0.95,s.light.y);
        color = mix(color,air(back),mirror)+sunTint()*(glint*0.75);
        s.albedo.a = sat(s.albedo.a+(1.0-s.albedo.a)*(mirror+glint));
    }
    if (block >= 10 && block < 20 && s.vertexEmission > 0.0) {
        float bright = smoothstep(0.10,0.75,max(c.r,max(c.g,c.b)));
        if (block==10 || block==12) bright *= smoothstep(0.22,0.70,am_luma(c));
        if (block==15 || block==19) bright *= 0.65;
        s.id = block;
        s.emission = s.vertexEmission;
        color = mix(color,max(0.88*color,c*(vec3(0.72)+lampColor(block)*0.91)),bright);
    }
    if (openWorld()) color = sceneFog(color,s.pos,s.dist);
    else color = am_vanillaFog(vec4(color,1.0),s.dist).rgb;
    if (am_state.x == 0) {
        color = develop(color*EXPOSURE,0.0);
        if (am_weather.w > 0.5 || am_eye.w > 0.0) color = am_vanillaFog(vec4(color,1.0),s.dist).rgb;
    }
    return vec4(color,s.albedo.a);
}

void main() {
    AmSurface s;
    s.pos = am_vPos;
    s.uv = am_vUv;
    s.tint = am_vColor;
    s.albedo = am_vBeyond > 0.5 ? s.tint : am_texel(am_vUv)*s.tint;
    s.lightmap = am_vLight;
    s.light = clamp(am_vLm,0.0,1.0);
    vec3 n = cross(dFdx(am_vPos),dFdy(am_vPos));
    n *= inversesqrt(max(dot(n,n),1e-16));
    s.normal = dot(n, am_vPos)>0.0 ? -n : n;
    s.dist = length(am_vPos);
    s.role = AM_ROLE;
    s.vary = vec4(0.0);
    s.blockId = am_vBlockId;
    s.grain = am_vBeyond > 0.5 ? 0.645 : clamp(0.645*textureLod(gtexture,am_vUv,0.0).g/max(textureLod(gtexture,am_vUv,4.0).g,0.02),0.0,1.0);
    s.vertexEmission = am_vEmission;
    s.emission = 0.0;
    s.beyond = am_vBeyond;
    s.id = 0;
    am_color = shade(s);
    if (am_vBeyond > 0.5) {
        float rim = length(s.pos.xz) / max(1.0,am_cameraDelta.w);
        if (rim >= 1.0) discard;
        am_color.a *= 1.0 - smoothstep(0.91,1.0,rim);
    }
#ifdef AM_CUT
    if (am_color.a < alphaTestRef) discard;
#endif
#ifdef AM_WRITE_MATERIAL
    float waterDepth = (1.0 - gl_FragCoord.z) * 65536.0;
am_material = s.id == 1 ? vec4(s.light.x, (1.0+s.light.y*254.0)/255.0,
        floor(waterDepth)/65535.0, fract(waterDepth)) : s.blockId == 1 ? vec4(0.0,0.0,floor(waterDepth)/65535.0,fract(waterDepth)) : vec4(0.0);

#endif
}
