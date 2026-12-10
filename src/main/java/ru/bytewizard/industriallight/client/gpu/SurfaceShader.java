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
        out vec4 result;
        """+VoxelTraceGlsl.FUNCTIONS+SurfaceGeometryGlsl.FUNCTIONS+"""
        vec3 upsample(ivec2 pixel,float distance){
            ivec2 size=textureSize(effects,0);
            vec2 uv=(vec2(pixel)+0.5)/vec2(extent)*vec2(size)-0.5;
            ivec2 base=ivec2(floor(uv));
            vec2 t=fract(uv);
            vec3 sum=vec3(0);
            float weight=0.0;
            for(int y=0;y<2;y++)for(int x=0;x<2;x++){
                vec4 tap=texelFetch(effects,clamp(base+ivec2(x,y),ivec2(0),size-1),0);
                float spatial=(x==0?1.0-t.x:t.x)*(y==0?1.0-t.y:t.y);
                float tolerance=max(0.10,distance*0.018);
                float w=tap.a>0.0?spatial*max(0.0,1.0-abs(tap.a-distance)/tolerance):0.0;
                sum+=tap.rgb*w;weight+=w;
            }
            // Avoid amplifying a single very weak tap at a silhouette.
            return sum/max(weight,0.30);
        }
        vec3 bloomAt(ivec2 pixel){
            vec2 uv=(vec2(pixel)+0.5)/vec2(extent);
            vec2 stepSize=vec2(2.0)/vec2(textureSize(bloom,0));
            vec3 sum=texture(bloom,uv).rgb*0.20;
            sum+=(texture(bloom,uv+vec2(stepSize.x,0)).rgb+texture(bloom,uv-vec2(stepSize.x,0)).rgb
                 +texture(bloom,uv+vec2(0,stepSize.y)).rgb+texture(bloom,uv-vec2(0,stepSize.y)).rgb)*0.12;
            sum+=(texture(bloom,uv+stepSize).rgb+texture(bloom,uv-stepSize).rgb
                 +texture(bloom,uv+vec2(stepSize.x,-stepSize.y)).rgb+texture(bloom,uv+vec2(-stepSize.x,stepSize.y)).rgb)*0.08;
            return sum*0.055;
        }
        void main(){
            ivec2 pixel=ivec2(gl_FragCoord.xy);
            vec4 base=texelFetch(sceneColor,pixel,0);
            result=base;
            float d=depthAt(pixel);
            vec3 p=positionAt(pixel,min(d,0.999999));
            vec3 dx=dFdx(p),dy=dFdy(p);
            if(d>=0.999999){
                if(hasBloom!=0)result=vec4(toSrgb(toLinear(base.rgb)+bloomAt(pixel)),base.a);
                return;
            }
            if(!validPosition(p))return;
            vec3 n=fastNormal(pixel,d,p,dx,dy);
            if(dot(n,n)<0.5){
                if(hasBloom!=0)result=vec4(toSrgb(toLinear(base.rgb)+bloomAt(pixel)),base.a);
                return;
            }
            vec3 surface=p+cameraLocal;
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
            vec4 lighting=faceLight(surface,n,hasGeometry!=0);
            float peak=max(lighting.r,max(lighting.g,lighting.b));
            vec3 emitter=hasGeometry!=0?fixtureLight(surface,n):vec3(0);
            float e=max(emitter.r,max(emitter.g,emitter.b));
            if(peak<=0.0&&e<=0.0&&hasEffects==0&&hasBloom==0)return;
            vec3 linear=toLinear(base.rgb);
            // At zero energy the transform continuously becomes identity; no sudden hue switch.
            if(peak>0.0){
                vec3 chroma=lighting.rgb/peak;
                float tint=0.78*smoothstep(0.0,0.48,peak);
                linear*=mix(vec3(1),chroma,tint)*(vec3(1)+lighting.rgb*0.35);
            }
            if(e>0.0)linear=mix(linear,max(linear*0.15,emitter),smoothstep(0.0,0.3,e)*0.85);
            if(hasEffects!=0)linear+=upsample(pixel,length(p));
            if(hasBloom!=0)linear+=bloomAt(pixel);
            result=vec4(toSrgb(linear),base.a);
        }
        """;
}
