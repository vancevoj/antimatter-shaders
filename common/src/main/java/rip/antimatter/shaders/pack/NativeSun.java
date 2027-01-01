package rip.antimatter.shaders.pack;

/** Native depth-only sun map. The linear center has 3x the resolution along each axis. */
final class NativeSun {
    private NativeSun() {}

    // The same continuous projection on caster and receiver. Its derivative
    // is 3/(1+k*r)^2. Past the center it reaches the original map edge at 1.
    static final String SHAPE = """
            vec2 am_sunWarp(vec2 xy) {
                vec2 d = max(abs(xy)-0.09,0.0);
                vec2 q = sign(xy)*(3.0*min(abs(xy),0.09) + (3.0*d)/(1.0+3.01069*d));
            #ifdef AM_SEPARATE_PLAYER
                q.x = min(0.75,q.x*0.875-0.125);
            #endif
                return q;
            }
            """;

    static final String CASTER = """
            #version 330 core
            in vec3 vaPosition;
            in vec2 vaUV0;
            uniform mat4 projectionMatrix, modelViewMatrix;
            uniform vec3 chunkOffset;
            out vec2 am_vUv;
            """ + SHAPE + """
            void main() {
                vec4 p = projectionMatrix * (modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0));
                gl_Position = vec4(am_sunWarp(p.xy),p.zw);
                am_vUv = vaUV0;
            }
            """;

    // What moves. The right eighth is exclusively for the first-person silhouette, which is seen closest.
    // Its anchor is light-space eye position, independent of the terrain grid.
    static final String PLAYER = """
            #version 330 core
            in vec3 vaPosition;
            in vec2 vaUV0;
            uniform mat4 projectionMatrix, modelViewMatrix, nativeShadowMatrix;
            uniform vec3 chunkOffset;
            uniform bool firstPersonCamera;
            uniform vec3 relativeEyePosition;
            uniform int entityId;
            out vec2 am_vUv;
            """ + SHAPE + """
            void main() {
                vec4 p = projectionMatrix * (modelViewMatrix * vec4(vaPosition + chunkOffset, 1.0));
                if (firstPersonCamera && entityId == AM_SELF) {
                    // Match a freshly extracted player to the frame being shown.
                    // Account for the eye/camera gap only in first person. The
                    // game owns vertical camera smoothing during jumps and sneaks.
                    vec2 offset = relativeEyePosition.xz;
                    if (dot(offset,offset) < 4.0)
                        p.xyz += mat3(nativeShadowMatrix)*vec3(offset.x,0.0,offset.y);
                    vec2 eye = nativeShadowMatrix[3].xy - 0.79*nativeShadowMatrix[1].xy;
                    p.xy = (p.xy-eye)*AM_PLAYER_SCALE + vec2(0.875,0.0);
                    p.x = max(0.75,p.x);
                } else {
                    p.xy = am_sunWarp(p.xy);
                }
                gl_Position = p;
                am_vUv = vaUV0;
            }
            """;

    static String separate(String code, float reach) {
        String flags = "#define AM_SEPARATE_PLAYER 1\n#define AM_SELF " + PackInfo.Shadow.SELF + "\n#define AM_PLAYER_SCALE " + (reach/12.8f) + "\n";
        return code.contains("#version 330 core") ? code.replace("#version 330 core\n","#version 330 core\n"+flags) : flags+code;
    }

    // Only cutouts and actors need coverage. The solid pass can use early depth.
    static final String SOLID = """
            #version 330 core
            void main() {}
            """;

    static final String COVERAGE = """
            #version 330 core
            uniform sampler2D gtexture;
            in vec2 am_vUv;
            void main() {
                if (texture(gtexture, am_vUv).a < 0.4) discard;
            }
            """;

    /** Stained glass, ice, slime: only the color they let through. Water is left out, it has its own light below the surface. */
    static final String PANE = CASTER.replace("in vec2 vaUV0;\n", "in vec2 vaUV0;\nin vec4 vaColor;\nin vec4 mc_Entity;\n").replace("out vec2 am_vUv;\n", "out vec2 am_vUv;\nout vec4 am_vTint;\n")
            .replace("    am_vUv = vaUV0;\n", "    am_vUv = vaUV0;\n    am_vTint = vaColor;\n    if (int(mc_Entity.x+0.5) == 1) gl_Position = vec4(2.0,2.0,2.0,1.0);\n");

    static final String STAIN = """
            #version 330 core
            uniform sampler2D gtexture;
            in vec2 am_vUv;
            in vec4 am_vTint;
            layout(location=0) out vec4 am_stain;
            void main() {
                vec4 c = texture(gtexture, am_vUv) * am_vTint;
                float most = max(c.r, max(c.g, c.b));
                vec3 pure = c.rgb / max(most, 0.05);
                am_stain = vec4(mix(vec3(1.0), pure * pure * (0.35 + 0.65 * most), clamp(c.a * 1.9, 0.0, 1.0)), 1.0);
            }
            """;

    /** Without colored light: nothing is tinted. */
    static final String CLEAR = """
            vec3 am_sunGlass(vec3 pos) { return vec3(1.0); }
            """;

    /** The color the sun has taken on where something see-through stands before it. */
    static final String GLASS = """
            uniform sampler2DShadow shadowtex0;
            uniform sampler2D shadowcolor0;
            vec3 am_sunGlass(vec3 pos) {
                vec3 world = (am_shadowMatrix * vec4(pos,1.0)).xyz;
                vec3 q = vec3(am_sunWarp(world.xy),world.z)*0.5+0.5;
                if (any(greaterThan(abs(q-0.5),vec3(0.499)))) return vec3(1.0);
                float open = textureLod(shadowtex0,q-vec3(0.0,0.0,0.0004),0.0);
                return open > 0.99 ? vec3(1.0) : mix(textureLod(shadowcolor0,q.xy,0.0).rgb,vec3(1.0),open);
            }
            """;

    static final String OPEN = """
            float am_shadow(vec3 pos, vec3 normal, float spread) { return 1.0; }
            """;

    static final String SAMPLE = SHAPE + """
            uniform sampler2DShadow shadowtex0;
            #ifdef AM_SEPARATE_PLAYER
            uniform bool firstPersonCamera;
            float am_person(vec3 world,float spread) {
                vec2 eye = am_shadowMatrix[3].xy-0.79*am_shadowMatrix[1].xy;
                vec2 p = (world.xy-eye)*(AM_PLAYER_SCALE*0.5);
                if (!firstPersonCamera || abs(p.x)>0.060 || abs(p.y)>0.09) return 1.0;
                vec3 q = vec3(p+vec2(0.9375,0.5),world.z*0.5+0.49997);
                vec3 delta = vec3(am_shadowInfo.y*spread*1.53,0.0,0.0);
                return 0.25*(textureLod(shadowtex0,q+delta,0.0)+textureLod(shadowtex0,q-delta,0.0)
                            +textureLod(shadowtex0,q+delta.yxz,0.0)+textureLod(shadowtex0,q-delta.yxz,0.0));
            }
            #endif
            float am_shadow(vec3 pos, vec3 normal, float spread) {
                vec3 world = (am_shadowMatrix * vec4(pos,1.0)).xyz;
                vec3 face = mat3(am_shadowMatrix) * normal;
                vec2 local = max(abs(world.xy)-0.09,0.0);
                vec2 denominator = 1.0 + 3.01069*local;
                vec2 footprint = (am_shadowInfo.y/3.0)*denominator*denominator;
            #ifdef AM_SEPARATE_PLAYER
                footprint.x *= (8.0/7.0);
            #endif
                float bias = max(footprint.x,footprint.y) * (2.0*am_shadowInfo.z);
                vec3 point = world + face*(bias*(0.67+0.44*spread)+0.00065*length(pos));
                vec3 q = vec3(am_sunWarp(point.xy),point.z)*0.5+0.5;
                if (any(greaterThan(abs(q-0.5),vec3(0.499)))) return 1.0;
                // The receiver's own slope at the four fixed comparison points.
                // No dependence on frame, reconstructed history, or screen pixel.
                float ratio = 2.0*am_shadowInfo.z/256.05;
                vec2 slope = (face.xy*ratio) / max(-face.z/ratio,0.001);
                slope = footprint * clamp(slope,vec2(-5.0*ratio),vec2(5.0*ratio));
                float base = q.z - dot(abs(slope),vec2(0.90)) - 0.000035;
                vec2 shift = am_shadowInfo.y * vec2(spread);
                vec2 plane = slope * spread;
                vec3 a = vec3(shift,plane.x+plane.y);
                vec3 b = vec3(shift.x,-shift.y,plane.x-plane.y);
                vec3 center = vec3(q.xy,base);
                float shadow = 0.25*(textureLod(shadowtex0,center+a,0.0)+textureLod(shadowtex0,center-a,0.0)
                           + textureLod(shadowtex0,center+b,0.0)+textureLod(shadowtex0,center-b,0.0));
            #ifdef AM_SEPARATE_PLAYER
                shadow = min(shadow,am_person(world,spread));
            #endif
                return shadow;
            }
            """;
}
