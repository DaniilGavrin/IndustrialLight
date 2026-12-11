package ru.bytewizard.industriallight.client.gpu;

/** Full-resolution color composite. No DDA or volume marching in this shader. */
final class SurfaceShader {
    private SurfaceShader(){}
    static final String FRAGMENT="""
        #version 150
        #define IL_TRACE 0
        uniform sampler2D sceneColor;
        uniform usampler3D field;
        uniform usampler3D geometry;
        uniform ivec3 volumeOffset;
        uniform int surfaceMode;
        uniform int hasGeometry;
        uniform int hasEffects;
        uniform int hasBloom;
        uniform sampler2D effects;
        uniform sampler2D bloom;
        uniform sampler2D effectNormals;
        uniform int hasFog;
        uniform sampler2D fogColor;
        uniform sampler2D fogDepthTexture;
        uniform float fogRange;
        out vec4 result;
        """+VoxelTraceGlsl.FUNCTIONS+SurfaceGeometryGlsl.FUNCTIONS+"""
        vec3 upsample(ivec2 pixel,float distance,vec3 n,float sig){
            ivec2 size=textureSize(effects,0);
            vec2 uv=(vec2(pixel)+0.5)/vec2(extent)*vec2(size)-0.5;
            ivec2 base=ivec2(floor(uv));
            vec2 t=fract(uv);
            vec3 sum=vec3(0);
            float weight=0.0;
            for(int y=0;y<2;y++)for(int x=0;x<2;x++){
                ivec2 coord=clamp(base+ivec2(x,y),ivec2(0),size-1);
                vec4 tap=texelFetch(effects,coord,0);
                if(tap.a<=0.0)continue;
                float spatial=(x==0?1.0-t.x:t.x)*(y==0?1.0-t.y:t.y);
                float tolerance=max(0.10,distance*0.018);
                float w=spatial*max(0.0,1.0-abs(tap.a-distance)/tolerance);
                if(w<=0.0)continue;
                vec4 normal=texelFetch(effectNormals,coord,0);
                if(normal.a!=sig||dot(normal.xyz,n)<=.90)continue;
                sum+=tap.rgb*w;weight+=w;
            }
            // Avoid amplifying a single very weak tap at a silhouette.
            return sum/max(weight,0.30);
        }
        vec3 bloomAt(ivec2 pixel){
            return texture(bloom,(vec2(pixel)+0.5)/vec2(extent)).rgb*.055;
        }
        // Bilateral reconstruction: no bright background fog bleeding across
        // foreground crops, pipes or door silhouettes.
        vec4 fogAt(ivec2 pixel,float distance){
            ivec2 size=textureSize(fogColor,0);
            vec2 uv=(vec2(pixel)+.5)/vec2(extent)*vec2(size)-.5;
            ivec2 base=ivec2(floor(uv));
            vec2 t=fract(uv);
            vec4 sum=vec4(0);float weight=0.0;
            float target=min(distance,fogRange);
            float tolerance=max(.22,target*.045);
            for(int y=0;y<2;y++)for(int x=0;x<2;x++){
                ivec2 c=clamp(base+ivec2(x,y),ivec2(0),size-1);
                float depth=texelFetch(fogDepthTexture,c,0).r;
                if(depth<=0.0)continue;
                float spatial=(x==0?1.0-t.x:t.x)*(y==0?1.0-t.y:t.y);
                float w=spatial*max(0.0,1.0-abs(depth-target)/tolerance);
                if(w>0.0){sum+=texelFetch(fogColor,c,0)*w;weight+=w;}
            }
            if(weight<.001)return vec4(0,0,0,1);
            // Low-confidence edge samples fade to clear air instead of leaking fog.
            return mix(vec4(0,0,0,1),sum/weight,min(1.0,weight/.3));
        }
        vec3 applyFog(vec3 linear,ivec2 pixel,float distance){
            if(hasFog==0)return linear;
            vec4 f=fogAt(pixel,distance);
            // Beer-Lambert scene attenuation + in-scattered RGB radiance.
            // Soft display headroom avoids converting strong colored scattering to white.
            linear=clamp(linear,0.0,1.0)*f.a;
            return linear+(vec3(1)-linear)*(vec3(1)-exp(-max(f.rgb,vec3(0))));
        }
        void main(){
            ivec2 pixel=ivec2(gl_FragCoord.xy);
            vec4 base=texelFetch(sceneColor,pixel,0);
            result=base;
            float d=depthAt(pixel);
            vec3 p=positionAt(pixel,min(d,0.999999));
            vec3 dx=dFdx(p),dy=dFdy(p);
            if(d>=0.999999){
                vec3 sky=toLinear(base.rgb);
                if(hasBloom!=0)sky+=(vec3(1)-sky)*(vec3(1)-exp(-max(bloomAt(pixel),vec3(0))));
                if(hasFog!=0||hasBloom!=0)result=vec4(toSrgb(applyFog(sky,pixel,fogRange)),base.a);
                return;
            }
            if(!validPosition(p))return;
            vec3 n=fastNormal(pixel,d,p,dx,dy,hasGeometry!=0);
            bool normalValid=dot(n,n)>=.5;
            vec3 surface=p+cameraLocal;
            if(!normalValid&&(surfaceMode==4||surfaceMode==5))return;
            if(surfaceMode==5){result=vec4(n*0.5+0.5,base.a);return;}
            if(surfaceMode==4){
                uint material=materialAt(ivec3(floor(surface-n*0.12)));
                vec3 c=kind(material)==2u?vec3(1,0,1):kind(material)==1u?unpackRgb(material):kind(material)==3u?mix(unpackRgb(material),vec3(.2,.7,1),.4):vec3(0,.7,.8);
                result=vec4(mix(base.rgb,c,.8),base.a);return;
            }
            if(surfaceMode==2){
                vec4 exact=sampleField(surface+n*0.12);
                if(exact.a>0.0)result=vec4(mix(base.rgb,vec3(exact.a,.22+.65*exact.a,.05),.72),base.a);
                return;
            }
            vec4 lighting=normalValid?faceLight(surface,n,hasGeometry!=0):fallbackLight(surface,p);
            float peak=max(lighting.r,max(lighting.g,lighting.b));
            ivec3 block=ivec3(floor(surface-n*.02));
            uint material=hasGeometry!=0?materialAt(block):0u;
            vec3 emitter=normalValid?fixtureEmission(material,block,surface,n):vec3(0);
            float e=max(emitter.r,max(emitter.g,emitter.b));
            vec3 extra=vec3(0);
            if(hasEffects!=0&&normalValid)extra+=upsample(pixel,length(p),n,signature(material));
            if(hasBloom!=0)extra+=bloomAt(pixel);
            if(hasFog==0&&peak<=0.0&&e<=0.0&&max(extra.r,max(extra.g,extra.b))<=0.0)return;
            vec3 linear=toLinear(base.rgb);
            // At zero energy the transform continuously becomes identity; no sudden hue switch.
            if(peak>0.0){
                vec3 chroma=lighting.rgb/peak;
                float tint=0.95*smoothstep(0.0,0.48,peak);
                // The block-light adapter supplies the scalar response before this pass.
                // Never replace a dark texel with a map-color/voxel-average floor.
                linear*=mix(vec3(1),chroma,tint);
                // Monotonic, bounded gain: white stays white and adjacent texels keep
                // their contrast even when many lights saturate the scalar field.
                linear+=linear*(vec3(1)-linear)*lighting.rgb*.35;
            }
            if(e>0.0){
                // Preserve base fixture detail instead of replacing its entire face with a flat RGB value.
                // This is a local emissive response, not full HDR scene tone mapping.
                float detail=clamp(dot(base.rgb,vec3(.2126,.7152,.0722)),0.0,1.0);
                vec3 emitted=emitter*(.45+.55*detail);
                linear=mix(linear,max(linear*.15,emitted),smoothstep(0.0,.3,e)*.85);
            }
            // Compress only additional effects into remaining highlight headroom.
            // Avoid hard clipping large regions to a constant RGB value.
            linear=clamp(linear,0.0,1.0);
            linear+=(vec3(1)-linear)*(vec3(1)-exp(-max(extra,vec3(0))));
            result=vec4(toSrgb(applyFog(linear,pixel,length(p))),base.a);
        }
        """;
}
