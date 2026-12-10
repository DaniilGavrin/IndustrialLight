package ru.bytewizard.industriallight.client.gpu;

/** GLSL 150 portable fragment path; compute support is not required for tracing. */
final class SurfaceShader {
    private SurfaceShader(){}
    static final String FRAGMENT="""
        #version 150
        uniform sampler2D sceneColor;
        uniform sampler2D sceneDepth;
        uniform usampler3D field;
        uniform usampler3D geometry;
        uniform mat4 inverseViewProjection;
        uniform vec3 cameraLocal;
        uniform ivec2 extent;
        uniform ivec3 volumeOffset;
        uniform int surfaceMode;
        uniform int rayCount;
        uniform float rayRange;
        uniform int fogSteps;
        out vec4 result;

        vec3 positionAt(ivec2 pixel,float d) {
            vec2 uv=(vec2(pixel)+0.5)/vec2(extent);
            vec4 p=inverseViewProjection*vec4(uv*2.0-1.0,d*2.0-1.0,1.0);
            return p.xyz/p.w;
        }
        bool inside(ivec3 cell) {
            return all(greaterThanEqual(cell,ivec3(0)))&&all(lessThan(cell,textureSize(field,0).xzy));
        }
        ivec3 physical(ivec3 cell){return ((cell+volumeOffset)%textureSize(field,0).xzy).xzy;}
        vec3 unpackRgb(uint v) {
            return vec3(float((v>>16u)&255u),float((v>>8u)&255u),float(v&255u))/255.0;
        }
        vec4 sampleField(vec3 p) {
            ivec3 cell=ivec3(floor(p));
            if(!inside(cell))return vec4(0.0);
            uint v=texelFetch(field,physical(cell),0).r;
            return vec4(unpackRgb(v),float(v>>24u)/15.0);
        }
        uint materialAt(ivec3 cell) {
            if(!inside(cell))return 0x02000000u;
            return texelFetch(geometry,physical(cell),0).r;
        }
        uint kind(uint v) {return (v>>24u)&3u;}
        float roughness(uint v){return kind(v)==1u?max(0.08,float((v>>27u)&31u)/31.0):0.8;}
        bool metallic(uint v){return ((v>>24u)&4u)!=0u;}
        vec3 linearAlbedo(uint v) {
            vec3 c=unpackRgb(v);
            return vec3(c.r<=0.04045?c.r/12.92:pow((c.r+0.055)/1.055,2.4),c.g<=0.04045?c.g/12.92:pow((c.g+0.055)/1.055,2.4),c.b<=0.04045?c.b/12.92:pow((c.b+0.055)/1.055,2.4));
        }
        vec3 glassFilter(uint v){return vec3(0.08)+0.85*linearAlbedo(v);}
        vec3 traceRay(vec3 origin,vec3 direction) {
            ivec3 cell=ivec3(floor(origin));
            if(kind(materialAt(cell))!=0u)return vec3(0.0);
            ivec3 stepCell=ivec3(sign(direction));
            vec3 delta=1.0/max(abs(direction),vec3(1e-6));
            vec3 boundary=vec3(cell)+vec3(max(stepCell,ivec3(0)));
            vec3 next=abs(boundary-origin)*delta;
            if(abs(direction.x)<1e-6)next.x=1e8;
            if(abs(direction.y)<1e-6)next.y=1e8;
            if(abs(direction.z)<1e-6)next.z=1e8;
            vec3 transmission=vec3(1.0);
            // A bounded Amanatides-Woo style traversal: never skip an occupied voxel.
            for(int i=0;i<32;i++){
                ivec3 previous=cell;
                float t;
                if(next.x<=next.y&&next.x<=next.z){t=next.x;next.x+=delta.x;cell.x+=stepCell.x;}
                else if(next.y<=next.z){t=next.y;next.y+=delta.y;cell.y+=stepCell.y;}
                else{t=next.z;next.z+=delta.z;cell.z+=stepCell.z;}
                if(t>rayRange||!inside(cell))return vec3(0.0);
                uint m=materialAt(cell);
                if(kind(m)==2u)return vec3(0.0);
                if(kind(m)==3u){transmission*=glassFilter(m);continue;}
                if(kind(m)==1u){
                    vec3 incoming=sampleField(vec3(previous)+vec3(0.5)).rgb;
                    return transmission*incoming*linearAlbedo(m)/(1.0+0.12*t*t);
                }
            }
            return vec3(0.0);
        }
        vec3 reflected(vec3 origin,vec3 normal,vec3 view,uint material,vec4 light) {
            float rough=roughness(material);
            vec3 ideal=reflect(-view,normal);
            vec3 tangent=normalize(cross(abs(normal.y)<0.95?vec3(0,1,0):vec3(1,0,0),normal));
            vec3 bitangent=cross(normal,tangent);
            vec3 sum=vec3(0.0);
            for(int i=0;i<4;i++){
                if(i>=rayCount)break;
                float angle=float(i)*2.39996323;
                vec3 offset=tangent*cos(angle)+bitangent*sin(angle);
                vec3 dir=normalize(mix(ideal,normal,rough*0.5)+offset*rough*0.35);
                if(dot(dir,normal)>0.0)sum+=traceRay(origin,dir);
            }
            sum/=max(float(rayCount),1.0);
            vec3 f0=metallic(material)?max(linearAlbedo(material),vec3(0.04)):vec3(0.04);
            vec3 fresnel=f0+(vec3(1.0)-f0)*pow(1.0-clamp(dot(normal,view),0.0,1.0),5.0);
            // Bound visual reflection by local authoritative light; do not light unlit gameplay cells.
            return min(sum,vec3(light.a))*fresnel*(1.0-rough*0.6)*0.45;
        }
        vec3 fog(vec3 endpoint) {
            if(fogSteps<=0)return vec3(0.0);
            float distance=min(length(endpoint),20.0);
            if(distance<0.01)return vec3(0.0);
            vec3 dir=normalize(endpoint);
            vec3 accumulated=vec3(0.0);
            float stepLength=distance/float(fogSteps);
            for(int i=0;i<12;i++){
                if(i>=fogSteps)break;
                vec3 p=cameraLocal+dir*(float(i)+0.5)*stepLength;
                uint m=kind(materialAt(ivec3(floor(p))));
                if(m==3u)continue;
                if(m!=0u)break;
                accumulated+=sampleField(p).rgb*stepLength*0.007;
            }
            return min(accumulated,vec3(0.12));
        }
        void main() {
            ivec2 pixel=ivec2(gl_FragCoord.xy);
            vec4 base=texelFetch(sceneColor,pixel,0);
            float d=texelFetch(sceneDepth,pixel,0).r;
            vec3 p=positionAt(pixel,min(d,0.999999));
            vec3 dx=dFdx(p),dy=dFdy(p);
            result=base;
            if(d>=0.999999||any(isnan(p))||any(isinf(p)))return;
            if(length(p)>72.0)return;
            vec3 normal=cross(dx,dy);
            float n2=dot(normal,normal);
            if(n2<1e-10||n2>100.0||any(isnan(normal))||any(isinf(normal)))return;
            normal*=inversesqrt(n2);
            if(dot(normal,-p)<0.0)normal=-normal;
            vec3 surface=p+cameraLocal;
            if(surfaceMode==5){result=vec4(normal*0.5+0.5,base.a);return;}
            uint material=0u;
            if(surfaceMode==3||surfaceMode==4)material=materialAt(ivec3(floor(surface-normal*0.08)));
            if(surfaceMode==4){
                vec3 color=kind(material)==2u?vec3(1.0,0.0,1.0):kind(material)==1u?unpackRgb(material):kind(material)==3u?mix(unpackRgb(material),vec3(0.2,0.7,1.0),0.4):vec3(0.0,0.7,0.8);
                result=vec4(mix(base.rgb,color,0.8),base.a);return;
            }
            vec4 lighting=sampleField(surface+normal*0.08);
            vec4 farther=sampleField(surface+normal*0.35);
            if(farther.a>lighting.a)lighting=farther;
            if(surfaceMode==2){
                if(lighting.a>0.0)result=vec4(mix(base.rgb,vec3(lighting.a,0.22+0.65*lighting.a,0.05),0.72),base.a);
                return;
            }
            vec3 linear=pow(max(base.rgb,vec3(0.0)),vec3(2.2));
            if(lighting.a>0.0){
                float peak=max(lighting.r,max(lighting.g,lighting.b));
                vec3 chroma=lighting.rgb/max(peak,0.0001);
                linear*=mix(vec3(1.0),chroma,0.68)*(vec3(1.0)+lighting.rgb*0.35);
                if(surfaceMode==3&&rayCount>0&&kind(material)==1u&&length(p)>0.001)
                    linear+=reflected(surface+normal*0.09,normal,normalize(-p),material,lighting);
            }
            if(surfaceMode==3&&fogSteps>0)linear+=fog(p);
            if(lighting.a<=0.0&&(surfaceMode!=3||fogSteps<=0))return;
            result=vec4(pow(clamp(linear,0.0,1.0),vec3(1.0/2.2)),base.a);
        }
        """;
}
