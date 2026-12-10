package ru.bytewizard.industriallight.client.gpu;

/** Half-resolution reflection/scattering with reprojected temporal history and a source-only bloom mask. */
final class EffectsShader {
    private EffectsShader(){}
    static final String FRAGMENT="""
        #version 150
        #define IL_TRACE 1
        #define IL_PATH 0
        uniform usampler3D field;
        uniform usampler3D geometry;
        uniform ivec3 volumeOffset;
        uniform int rayCount;
        uniform float rayRange;
        uniform int fogSteps;
        uniform float fogDensity;
        uniform ivec2 effectExtent;
        uniform int frameIndex;
        uniform int historyValid;
        uniform int bloomEnabled;
        uniform sampler2D history;
        uniform sampler2D normalHistory;
        uniform mat4 previousViewProjection;
        uniform vec3 cameraDelta;
        out vec4 result;
        out vec4 emission;
        out vec4 normalData;
        """+VoxelTraceGlsl.FUNCTIONS+SurfaceGeometryGlsl.FUNCTIONS+PbrGlsl.FUNCTIONS+PathTraceGlsl.FUNCTIONS+"""
        float hash(vec2 p){return fract(sin(dot(p,vec2(12.9898,78.233)))*43758.5453);}
        vec3 reflected(vec3 origin,vec3 n,vec3 view,Pbr material,vec4 light,float seed){
            float rough=material.rough;
            if(material.metal<.5&&rough>0.72)return vec3(0);
            vec3 ideal=reflect(-view,n);
            vec3 tangent=normalize(cross(abs(n.y)<.95?vec3(0,1,0):vec3(1,0,0),n));
            vec3 bitangent=cross(n,tangent);
            vec3 sum=vec3(0);
            for(int i=0;i<4;i++){
                if(i>=rayCount)break;
                float angle=(float(i)*.381966+seed)*6.2831853;
                vec3 offset=tangent*cos(angle)+bitangent*sin(angle);
                vec3 dir=normalize(mix(ideal,n,rough*.5)+offset*rough*.35);
                if(dot(dir,n)>0.0)sum+=traceRay(origin,dir);
            }
            sum/=max(float(rayCount),1.0);
            vec3 f0=mix(vec3(material.f0),material.albedo,material.metal);
            vec3 f=f0+(vec3(1)-f0)*pow(1.0-clamp(dot(n,view),0.0,1.0),5.0);
            return min(sum,vec3(light.a))*f*(1.0-rough*.6)*.45;
        }
        vec3 scattering(vec3 endpoint,float jitter){
            float distance=min(length(endpoint),20.0);
            if(fogSteps<=0||fogDensity<=0.0||distance<.01)return vec3(0);
            vec3 dir=normalize(endpoint),sum=vec3(0);
            float ds=distance/float(fogSteps),transmittance=1.0;
            float extinction=exp(-fogDensity*ds);
            for(int i=0;i<16;i++){
                if(i>=fogSteps)break;
                vec3 p=cameraLocal+dir*(float(i)+jitter)*ds;
                uint k=kind(materialAt(ivec3(floor(p))));
                if(k==3u)continue;
                if(k!=0u)break;
                sum+=sampleField(p).rgb*transmittance*(1.0-extinction);
                transmittance*=extinction;
            }
            // Conservative weak scattering, not white additive fog across the whole room.
            return min(sum*0.28,vec3(.018));
        }
        vec3 temporal(vec3 current,vec3 p,float distance,vec3 n,float sig){
            if(historyValid==0)return current;
            vec3 oldPosition=p+cameraDelta;
            vec4 clip=previousViewProjection*vec4(oldPosition,1);
            if(clip.w<=0.0)return current;
            vec2 uv=clip.xy/clip.w*.5+.5;
            if(any(lessThan(uv,vec2(0)))||any(greaterThanEqual(uv,vec2(1))))return current;
            ivec2 size=textureSize(history,0);
            ivec2 previousPixel=clamp(ivec2(uv*vec2(size)),ivec2(0),size-1);
            vec4 old=texelFetch(history,previousPixel,0);
            vec4 oldNormal=texelFetch(normalHistory,previousPixel,0);
            if(oldNormal.a!=sig||dot(oldNormal.xyz,n)<.94)return current;
            if(old.a<=0.0||abs(old.a-length(oldPosition))>max(.12,distance*.012))return current;
            vec3 bounded=clamp(old.rgb,max(vec3(0),current-vec3(.035)),current+vec3(.035));
            return mix(current,bounded,.78);
        }
        void main(){
            result=vec4(0);emission=vec4(0);normalData=vec4(0);
            ivec2 pixel=clamp(ivec2(gl_FragCoord.xy/vec2(effectExtent)*vec2(extent)),ivec2(0),extent-1);
            float d=depthAt(pixel);
            if(d>=.999999)return;
            vec3 p=positionAt(pixel,d);
            if(!validPosition(p))return;
            float distance=length(p);
            if(distance<.001)return;
            vec3 n=verifiedNormal(p,normalAt(pixel,d,p),true);
            if(dot(n,n)<.5)return;
            vec3 surface=p+cameraLocal;
            ivec3 materialCell=ivec3(floor(surface-n*.12));
            uint material=materialAt(materialCell);
            vec4 lighting=faceLight(surface,n,true);
            vec3 current=vec3(0);
            float seed=fract(hash(gl_FragCoord.xy)+float(frameIndex)*.61803399);
            if(lighting.a>0.02&&rayCount>0&&kind(material)==1u&&!fixture(material)){
                Pbr mapped=materialSample(material,materialCell,surface,n);
                #if IL_PATH
                current+=pathEstimate(surface+n*.12,n,normalize(-p),mapped,lighting,pixel,frameIndex);
                #else
                current+=reflected(surface+n*.12,mapped.normal,normalize(-p),mapped,lighting,seed);
                #endif
            }
            if(fogSteps>0)current+=scattering(p,.2+.6*seed);
            float sig=signature(material);
            result=vec4(temporal(current,p,distance,n,sig),distance);
            normalData=vec4(n,sig);
            if(bloomEnabled!=0)emission=vec4(fixtureLight(surface,n),1);
        }
        """;
    static final String PATH=FRAGMENT.replace("#define IL_PATH 0","#define IL_PATH 1");
}
