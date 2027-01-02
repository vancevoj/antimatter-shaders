package rip.antimatter.shaders.pack;

import rip.antimatter.shaders.fast.Codegen;
import rip.antimatter.shaders.fast.FastPack;
import rip.antimatter.shaders.fast.Plan;
import rip.antimatter.shaders.fast.NativeSource;
import java.io.IOException;
import java.util.Comparator;

/** Connect the original v1 generator to the attributes, uniforms and textures of both clients. */
final class NativeStages {
    private static final String GL = "#version 330 core";
    static final String QUAD = """
            #version 330 core
            in vec3 vaPosition;
            void main() {
                gl_Position = vec4(vaPosition.xy * 2.0 - 1.0, 0.0, 1.0);
            }
            """;

    static final String SURFACE = """
            #version 330 core
            in vec3 vaPosition;
            in vec4 vaColor;
            in vec2 vaUV0;
            in ivec2 vaUV2;
            in vec4 mc_Entity;
            in vec4 at_midBlock;
            uniform mat4 projectionMatrix, modelViewMatrix, gbufferModelViewInverse;
            uniform vec3 chunkOffset;
            uniform sampler2D lightmap;
            out vec4 am_vColor;
            out vec4 am_vLight;
            out vec2 am_vUv, am_vLm;
            out vec3 am_vPos;
            flat out int am_vBlockId;
            out float am_vEmission;
            flat out float am_vBeyond;
            void main() {
                vec4 view = modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0);
                gl_Position = projectionMatrix * view;
                am_vPos = (gbufferModelViewInverse * view).xyz;
                am_vColor = vaColor;
                am_vUv = vaUV0;
                am_vBeyond = mc_Entity.z > 1.5 ? 1.0 : 0.0; // distant land says so
                am_vLm = clamp((vec2(vaUV2) - 8.0) / 240.0, 0.0, 1.0);
                am_vLight = textureLod(lightmap, (am_vLm*15.0+0.5)/16.0, 0.0);
                am_vBlockId = max(0, int(mc_Entity.x+0.5));
                am_vEmission = clamp(at_midBlock.w/15.0,0.0,1.0);
            }
            """;

    /** What is no land: the same values, without a block's number. */
    static final String FIGURE = SURFACE.replace("in vec4 mc_Entity;\n", "").replace("in vec4 at_midBlock;\n", "")
            .replace("max(0, int(mc_Entity.x+0.5))", "0").replace("mc_Entity.z > 1.5 ? 1.0 : 0.0", "0.0").replace("clamp(at_midBlock.w/15.0,0.0,1.0)", "0.0");

    /** A column of rain or snow. Rain is told from snow by the color of its picture: snow has none. */
    static final String FALL = """
            #version 330 core
            in vec3 vaPosition;
            in vec4 vaColor;
            in vec2 vaUV0;
            in ivec2 vaUV2;
            uniform mat4 projectionMatrix, modelViewMatrix, gbufferModelViewInverse;
            uniform vec3 chunkOffset;
            uniform sampler2D gtexture;
            out vec4 am_vColor;
            out vec2 am_vUv, am_vLm;
            out vec3 am_vPos;
            flat out float am_vSnow;
            void main() {
                vec4 view = modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0);
                gl_Position = projectionMatrix * view;
                am_vPos = (gbufferModelViewInverse * view).xyz;
                am_vColor = vaColor;
                am_vUv = vaUV0;
                am_vLm = clamp((vec2(vaUV2) - 8.0) / 240.0, 0.0, 1.0);
                vec4 sum = vec4(0.0);
                for (int i=0; i<64; ++i) {
                    vec4 t = textureLod(gtexture, vec2(fract(float(i)*0.6180340), (float(i)+0.5)/64.0), 0.0);
                    sum += vec4(t.rgb*t.a, t.a);
                }
                vec3 c = sum.rgb / max(sum.a, 0.001);
                am_vSnow = max(c.r, c.g) > c.b * 0.86 ? 1.0 : 0.0;
            }
            """;

    static final String SKY = """
            #version 330 core
            in vec3 vaPosition;
            uniform mat4 projectionMatrix, modelViewMatrix;
            out vec3 am_vDir;
            void main() {
                vec4 v = modelViewMatrix * vec4(vaPosition, 1.0);
                gl_Position = projectionMatrix * v;
                am_vDir = v.xyz;
            }
            """;

    // On 26.4 the client streams the game's cloud corners to the 1.40
    // vertex interface. Preserve their positions, face tint and opacity.
    static final String CLOUD_VERTEX = """
            #version 140
            in vec3 vaPosition;
            in vec4 vaColor;
            uniform mat4 modelViewMatrix, projectionMatrix;
            out vec4 cloudTint;
            out float rangeToCloud;
            void main() {
                vec4 p = modelViewMatrix * vec4(vaPosition,1.0);
                gl_Position = projectionMatrix * p;
                cloudTint = vaColor;
                rangeToCloud = length(p.xyz);
            }
            """;
    static final String CLOUD_PIXEL = """
            #version 140
            in vec4 cloudTint;
            in float rangeToCloud;
            out vec4 cloud;
            void main() {
                float fade = 1.0 - smoothstep(512.0,1536.0,rangeToCloud);
                cloud = vec4(cloudTint.rgb,cloudTint.a*fade);
            }
            """;
    /** The same with the mark of water taken away behind the cloud. */
    static final String CLOUD_PIXEL_DRY = CLOUD_PIXEL.replace("#version 140", "#version 330 core").replace("out vec4 cloud;", "layout(location=0) out vec4 cloud;\nlayout(location=1) out vec4 dry;")
            .replace("cloudTint.a*fade);", "cloudTint.a*fade);\ndry = vec4(0.0);");

    /** The clouds of 1.21.1, drawn like the game does it, with the mark of water taken away behind them. */
    static final String PUFF_VERTEX = """
            #version 330 core
            in vec3 vaPosition;
            in vec2 vaUV0;
            in vec4 vaColor;
            uniform mat4 modelViewMatrix, projectionMatrix;
            out vec4 cloudTint;
            out vec2 cloudAt;
            out float rangeToCloud;
            void main() {
                vec4 p = modelViewMatrix * vec4(vaPosition,1.0);
                gl_Position = projectionMatrix * p;
                cloudTint = vaColor;
                cloudAt = vaUV0;
                rangeToCloud = length(p.xyz);
            }
            """;
    static final String PUFF_PIXEL = """
            #version 330 core
            uniform sampler2D gtexture;
            uniform float fogStart, fogEnd;
            uniform vec3 fogColor;
            in vec4 cloudTint;
            in vec2 cloudAt;
            in float rangeToCloud;
            layout(location=0) out vec4 cloud;
            layout(location=1) out vec4 dry;
            void main() {
                vec4 c = texture(gtexture,cloudAt)*cloudTint;
                if (c.a < 0.1) discard;
                float f = smoothstep(fogStart,max(fogEnd,fogStart+0.001),rangeToCloud);
                cloud = vec4(mix(c.rgb,fogColor,f),c.a);
                dry = vec4(0.0);
            }
            """;

    /** Under a sky that is darker than the game's fog, far clouds thin out towards the rim of their layer instead of turning into fog. */
    static final String PUFF_PIXEL_THIN = PUFF_PIXEL.replace("smoothstep(fogStart,max(fogEnd,fogStart+0.001),rangeToCloud)", "smoothstep(210.0,360.0,rangeToCloud)")
            .replace("vec4(mix(c.rgb,fogColor,f),c.a)", "vec4(c.rgb,c.a*(1.0-f))");

    private static final String UNIFORMS = """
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
            """;

    private static final String[][] MOTION = {
            {"am_frameIndex", "uniform int frameCounter;\n#define am_frameIndex frameCounter\n"},
            {"am_timeStep", "uniform float frameTime;\n#define am_timeStep frameTime\n"},
            {"am_prevView", "uniform mat4 gbufferPreviousModelView;\n#define am_prevView gbufferPreviousModelView\n"},
            {"am_prevProj", "uniform mat4 gbufferPreviousProjection;\n#define am_prevProj gbufferPreviousProjection\n"},
            {"am_moved", "uniform ivec3 previousCameraPositionInt;\nuniform vec3 previousCameraPositionFract;\n"
                    + "#define am_moved (vec3(cameraPositionInt - previousCameraPositionInt) + cameraPositionFract - previousCameraPositionFract)\n"},
    };

    private final FastPack pack;
    private final Plan plan;
    private final String frame;
    private final boolean shadows, overworld;
    private final float strip;

    NativeStages(FastPack pack, Plan plan, PackInfo.Shadow map, String folder) {
        this.pack = pack;
        this.plan = plan;
        shadows = map.on;
        strip = map.on ? map.distance : 0;
        overworld = folder.isEmpty();
        String daylight = overworld ? "4" : folder.equals("cavern") ? "0" : "hasSkylight && !hasCeiling ? 4 : 0";
        String state = "#define am_state ivec4(" + plan.level + ",0," + (plan.builtins.contains("material") ? 2 : 0)
                + ", (" + daylight + "))\n";
        String light = "#define am_shadowInfo vec4(" + (map.on ? "1.0" : "0.0") + ",1.0/" + map.resolution
                + ".0," + map.distance + ",0.0)\n";
        frame = UNIFORMS + state + light + (pack.defines.containsKey("AM_LOCAL_LIGHTS")
                ? "#define am_lampCamera am_camera.xyz\n" + rip.antimatter.shaders.lamps.PlacedLamps.GLSL : "#define am_lampTint(pos,normal,warm) (warm)\n") + (pack.noise ? NoiseVolume.GLSL : "");
    }

    String surface() {
        // Only the enclosed-world lighting model reads a vanilla lightmap.
        return overworld ? SURFACE.replace("uniform sampler2D lightmap;", "")
                .replace("textureLod(lightmap, (am_vLm*15.0+0.5)/16.0, 0.0)", "vec4(1.0)") : SURFACE;
    }

    private String lower(String source) {
        return source.replace(Codegen.FRAME_BLOCK, frame).replace("am_packFrame", "colortex" + NativeGraph.FRAME);
    }

    String frame() {
        String body = lower(Codegen.frameFsh(pack, GL));
        body = body.replace("#define AM_FRAME_PROGRAM 1", """
                #define AM_FRAME_PROGRAM 1
                uniform int heldItemId, heldItemId2, heldBlockLightValue, heldBlockLightValue2;
                """);
        return body;
    }

    String sky() {
        return lower(Codegen.skyFsh(pack, GL)).replace("uniform vec4 FogColor;", "");
    }

    static final boolean VULKAN = NativeStages.class.getResource("/rip/antimatter/shaders/vk/World.class") != null;

    private static final String MATERIAL = """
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
                vec2 uv;
                int id, blockId;
                float vertexEmission;
                float beyond;
                float grain; // how bright the block's picture is here, without its tint
            };
            vec4 am_vanillaFog(vec4 c,float d) {
                float f = smoothstep(fogStart, max(fogEnd,fogStart+0.001),d);
                return vec4(mix(c.rgb,am_fogColor.rgb,f),c.a);
            }
            layout(location=0) out vec4 am_color;
            #ifdef AM_WRITE_MATERIAL
            layout(location=1) out vec4 am_material;
            #endif
            #ifdef AM_COVER
            layout(location=1) out vec4 am_cover;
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
            """;

    private static final String DRAW = """
            void main() {
                AmSurface s;
                s.pos = am_vPos;
                s.uv = am_vUv;
                s.tint = am_vColor;
                vec4 picture = am_texel(am_vUv);
                s.albedo = picture*s.tint;
            #ifdef AM_LAND_GRAIN
                s.grain = AM_LAND_GRAIN; // real chunks far away (LandSkins)
            #else
                s.grain = picture.g;
            #endif
                s.lightmap = am_vLight;
                s.light = clamp(am_vLm,0.0,1.0);
                vec3 n = cross(dFdx(am_vPos),dFdy(am_vPos));
                n *= inversesqrt(max(dot(n,n),1e-16));
                s.normal = dot(n, am_vPos)>0.0 ? -n : n;
                s.dist = length(am_vPos);
                s.role = AM_ROLE;
                s.vary = vec4(0.0);
                s.blockId = am_vBlockId;
                s.vertexEmission = am_vEmission;
                s.emission = 0.0;
                s.beyond = am_vBeyond;
                s.id = 0;
                am_color = shade(s);
            #ifdef AM_CUT
                if (am_color.a < alphaTestRef) discard;
            #endif
            #ifdef AM_WRITE_MATERIAL
                am_material = s.id == 1 ? vec4(s.light.x,(1.0+s.light.y*254.0)/255.0,0.0,0.0) : vec4(0.0);
            #endif
            #ifdef AM_COVER
                am_cover = vec4(0.0,0.0,am_color.a,0.0);
            #endif
            }
            """;

    /** Living and other things: the pack's material with AM_FIGURE set. */
    /** {@code cover}: a block of glass or ice in the hand. It also says how much it hides, so the finish can put the water behind it and not over it. */
    String figure(boolean cover) {
        return lower(material(false).replaceFirst("#define AM_GBUFFERS 1", "#define AM_GBUFFERS 1\n#define AM_FIGURE 1\n" + (cover ? "#define AM_COVER 1\n" : "") + "uniform vec4 entityColor;")
                .replace("s.lightmap = am_vLight;", "s.albedo.rgb = mix(s.albedo.rgb,entityColor.rgb,entityColor.a);\n    s.lightmap = am_vLight;"));
    }

    /** Smoke, crumbs, sparks: in the game's own light. Only the splashes of rain are not blue here, they are as clear as the drops. */
    /** dry: the picture lies in front of the water, so the mark the finish shades water by has to go there. */
    String particle(boolean dry) {
        StringBuilder text = new StringBuilder(GL).append('\n');
        if (dry) text.append("#define AM_DRY 1\n");
        pack.defines.forEach((name,value) -> text.append("#define ").append(name).append(' ').append(value).append('\n'));
        return lower(text.append(frame).append("""
            uniform sampler2D gtexture;
            uniform float fogStart, fogEnd, alphaTestRef;
            in vec4 am_vColor, am_vLight;
            in vec2 am_vUv, am_vLm;
            in vec3 am_vPos;
            flat in int am_vBlockId;
            in float am_vEmission;
            flat in float am_vBeyond;
            layout(location=0) out vec4 am_color;
            #ifdef AM_DRY
            layout(location=1) out vec4 am_dry;
            #endif
            void main() {
                vec4 c = texture(gtexture,am_vUv)*am_vColor;
                if (c.a < max(alphaTestRef,0.02)) discard;
                if (am_weather.x > 0.05 && c.b > 0.35 && c.b > 1.6*c.r && c.b > 1.35*c.g) c = vec4(vec3(0.62,0.68,0.76),0.42*c.a);
                c.rgb *= am_vLight.rgb;
                float f = smoothstep(fogStart,max(fogEnd,fogStart+0.001),length(am_vPos));
                am_color = vec4(mix(c.rgb,am_fogColor.rgb,f),c.a);
            #ifdef AM_DRY
                am_dry = vec4(0.0);
            #endif
            }
            """).toString());
    }

    private static final String DROP = """
            struct AmDrop {
                vec4 picture, color;
                vec2 uv, light;
                vec3 pos;
                float dist;
                bool snow;
            };
            uniform sampler2D gtexture;
            in vec4 am_vColor;
            in vec2 am_vUv, am_vLm;
            in vec3 am_vPos;
            flat in float am_vSnow;
            layout(location=0) out vec4 am_color;
            """;

    /** mask: also says how much falls here, in the two last channels of the water's mark (rain, snow). */
    String weather(boolean mask) {
        StringBuilder text = new StringBuilder(GL).append("\n#define AM_WEATHER 1\n").append(mask ? "layout(location=1) out vec4 am_fall;\n" : "");
        pack.defines.forEach((name,value) -> text.append("#define ").append(name).append(' ').append(value).append('\n'));
        text.append(frame).append(NativeSource.functions(pack)).append(DROP).append("\n#line 1\n").append(NativeSource.weather(pack)).append("""

            void main() {
                AmDrop d;
                d.picture = texture(gtexture,am_vUv);
                d.color = am_vColor;
                d.uv = am_vUv;
                d.light = am_vLm;
                d.pos = am_vPos;
                d.dist = length(am_vPos);
                d.snow = am_vSnow > 0.5;
                am_color = weather(d);
            """).append(mask ? "am_fall = d.snow ? vec4(0.0,0.0,0.0,am_color.a) : vec4(0.0,0.0,am_color.a,0.0);\n" : "").append("}\n");
        return lower(text.toString());
    }

    String material(boolean water) {
        StringBuilder text = new StringBuilder(GL).append('\n');
        text.append("#define AM_GBUFFERS 1\n#define AM_EXT 1\n#define AM_ROLE ").append(water ? 2 : 0).append('\n');
        if (water && plan.builtins.contains("material")) text.append("#define AM_WRITE_MATERIAL 1\n");
        // On 26.4.1 a program with outputs of its own cuts plants out itself; on 1.21.1 the translator adds the same test.
        if (!water && VULKAN) text.append("#define AM_CUT 1\nuniform float alphaTestRef;\n");
        pack.defines.forEach((name,value) -> text.append("#define ").append(name).append(' ').append(value).append('\n'));
        text.append(frame).append(NativeSource.functions(pack)).append(MATERIAL);
        String sun = strip > 0 ? NativeSun.separate(NativeSun.SAMPLE,strip) : shadows ? NativeSun.SAMPLE : NativeSun.OPEN;
        text.append(shadows && pack.glass ? sun.replace("shadowtex0", "shadowtex1") + NativeSun.GLASS : sun + NativeSun.CLEAR);
        text.append("\n#line 1\n").append(NativeSource.material(pack)).append('\n').append(DRAW);
        return lower(text.toString());
    }

    String fragment(Plan.Step step) throws IOException {
        Codegen.Program shader = Codegen.step(pack, plan, step, GL);
        String source = lower(shader.fsh());
        if (step.inputs.containsKey("shadow") || step.inputs.containsKey("shadow_opaque")) {
            source = source.replace("#define AM_FRAGMENT 1", "#define AM_FRAGMENT 1\n#define AM_SUN_WARP 1\n" + (strip > 0 ? NativeSun.separate(NativeSun.SHAPE,strip) : NativeSun.SHAPE));
        }
        // What a pass needs to follow its last picture to where it stands now. Only where it is asked for: a value that changes
        // with every frame would keep programs from resting that do not read it.
        for (String[] ask : MOTION) if (source.contains(ask[0])) source = source.replace("#define AM_FRAGMENT 1", "#define AM_FRAGMENT 1\n" + ask[1]);
        String size = "vec2(viewWidth,viewHeight)";
        if (step.slot >= 0) {
            Plan.Slot slot = plan.slots.get(step.slot);
            size = slot.width() > 0 ? "vec2(" + slot.width() + "," + slot.height() + ")"
                    : "max(vec2(1.0),floor(" + size + "*" + slot.scale() + "+0.5))";
        }
        source = source.replace("uniform vec4 am_target;", "#define am_target vec4(" + size + ",1.0/" + size + ")")
                .replace("uniform float am_reset;", "#define am_reset 0.0");
        for (String key : step.inputs.keySet().stream().sorted(Comparator.comparingInt(String::length).reversed()).toList()) {
            Plan.Binding input = step.inputs.get(key);
            String resource = input.slot() >= 0 ? "colortex" + (NativeGraph.FIRST_SLOT + input.slot()) :
                    switch (input.builtin()) {
                        case "color" -> "colortex0";
                        case "material" -> "colortex2";
                        case "depth" -> "depthtex0";
                        case "depth_opaque" -> "depthtex1";
                        case "shadow" -> "shadowtex0";
                        case "shadow_opaque" -> "shadowtex1";
                        case "shadow_color" -> "shadowcolor0";
                        default -> throw new IOException("Unknown native binding " + input);
                    };
            source = source.replace("am_t_" + key, resource);
        }
        return source;
    }
}
