package ru.bytewizard.industriallight.client.gpu;

/** Material maps use representative planar block UVs, not baked quad UVs. */
final class PbrGlsl {
    private PbrGlsl(){}
    static final String FUNCTIONS="""
        uniform usampler3D materialIds;
        uniform sampler2D pbrAtlas;
        uniform int pbrEnabled;
        struct Pbr { vec3 albedo; vec3 normal; float rough; float metal; float f0; float ao; };
        uint materialId(ivec3 cell){
            if(pbrEnabled==0||!inside(cell))return 0u;
            return texelFetch(materialIds,physical(cell),0).r;
        }
        vec4 mapAt(uint id,int plane,vec2 uv){
            ivec2 tile=ivec2(int(id)%16,int(id)/16)*16;
            return texelFetch(pbrAtlas,tile+ivec2(clamp(fract(uv)*16.0,vec2(0),vec2(15)))+ivec2(0,plane*256),0);
        }
        Pbr materialSample(uint encodedMaterial,ivec3 cell,vec3 p,vec3 n){
            Pbr m;
            m.albedo=linearAlbedo(encodedMaterial);m.normal=n;m.rough=roughness(encodedMaterial);
            m.metal=metallic(encodedMaterial)?1.0:0.0;m.f0=.04;m.ao=1.0;
            uint id=materialId(cell);if(id==0u)return m;
            vec3 t=abs(n.x)>.5?vec3(0,0,1):vec3(1,0,0);
            vec3 b=normalize(cross(n,t));t=normalize(cross(b,n));
            vec2 uv=vec2(dot(p,t),-dot(p,b));
            vec4 albedo=mapAt(id,0,uv),normal=mapAt(id,1,uv),spec=mapAt(id,2,uv);
            if(albedo.a>.5)m.albedo=toLinear(albedo.rgb);
            if(normal.a>.5){
                vec2 xy=normal.rg*2.0-1.0;
                float z=sqrt(max(0.0,1.0-dot(xy,xy)));
                vec3 perturbed=t*xy.x-b*xy.y+n*z;
                if(dot(perturbed,perturbed)>.001)m.normal=normalize(perturbed);
                m.ao=normal.b;
            }
            if(spec.a>.5){
                m.rough=max(.045,(1.0-spec.r)*(1.0-spec.r));
                m.metal=spec.g>=230.0/255.0?1.0:0.0;
                m.f0=m.metal>.5?.04:clamp(spec.g,.02,.9);
            }
            return m;
        }
        """;
}
