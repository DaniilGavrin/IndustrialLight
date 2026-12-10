package ru.bytewizard.industriallight.client.gpu;

/** Shared shader source for actual surface tracing and the GPU readback probe. */
final class VoxelTraceGlsl {
    private VoxelTraceGlsl(){}
    static final String FUNCTIONS="""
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
        bool fixture(uint material){uint h=material>>24u;return h>=1u&&h<=45u&&(h&3u)==1u;}
        uint fixtureCode(uint material){return ((material>>24u)-1u)/4u;}
        vec3 fixtureLo(uint material){
            return (fixtureCode(material)&1u)==0u?vec3(0,.875,.3125):vec3(.3125,.875,0);
        }
        vec3 fixtureHi(uint material){
            return (fixtureCode(material)&1u)==0u?vec3(1,1,.6875):vec3(.6875,1,1);
        }
        bool fixtureContains(uint material,vec3 p){
            vec3 q=fract(p);
            return all(greaterThanEqual(q,fixtureLo(material)))&&all(lessThanEqual(q,fixtureHi(material)));
        }
        vec3 fixtureEmission(uint material,ivec3 cell,vec3 surface,vec3 normal){
            if(!fixture(material)||normal.y>-.95)return vec3(0);
            vec3 q=surface-vec3(cell);uint code=fixtureCode(material);
            if(abs(q.y-.875)>.016)return vec3(0);
            float across=(code&1u)==0u?q.z:q.x;
            float along=(code&1u)==0u?q.x:q.z;
            if((code&2u)!=0u)along=1.0-along;
            uint part=code/4u;
            float lo=part==2u?0.0:.0625,hi=part==1u?1.0:.9375;
            if(across<.375||across>.625||along<lo||along>hi)return vec3(0);
            return unpackRgb(material);
        }
        // Thin fixture intersection inside a voxel. Parallel slabs are checked explicitly.
        bool fixtureHit(uint material,ivec3 cell,vec3 origin,vec3 dir,float entry,float exit,out float t,out vec3 n){
            vec3 lo=vec3(cell)+fixtureLo(material),hi=vec3(cell)+fixtureHi(material);
            float nearT=-1e20,farT=1e20;n=vec3(0);t=0.0;
            for(int i=0;i<3;i++){
                if(abs(dir[i])<1e-6){
                    if(origin[i]<lo[i]||origin[i]>hi[i])return false;
                    continue;
                }
                float a=(lo[i]-origin[i])/dir[i],b=(hi[i]-origin[i])/dir[i];
                float nearAxis=min(a,b);
                if(nearAxis>nearT){nearT=nearAxis;n=vec3(0);n[i]=-sign(dir[i]);}
                farT=min(farT,max(a,b));
            }
            if(farT<max(nearT,entry)||nearT>exit||farT<0.0)return false;
            if(nearT<entry-.001)return false;
            t=max(entry,nearT);return true;
        }
        bool emptyPoint(vec3 p){
            uint m=materialAt(ivec3(floor(p)));
            return kind(m)==0u||(fixture(m)&&!fixtureContains(m,p));
        }
        float roughness(uint v){return kind(v)==1u?max(0.08,float((v>>27u)&31u)/31.0):0.8;}
        bool metallic(uint v){return ((v>>24u)&4u)!=0u;}
        vec3 linearAlbedo(uint v) {
            vec3 c=unpackRgb(v);
            return vec3(c.r<=0.04045?c.r/12.92:pow((c.r+0.055)/1.055,2.4),c.g<=0.04045?c.g/12.92:pow((c.g+0.055)/1.055,2.4),c.b<=0.04045?c.b/12.92:pow((c.b+0.055)/1.055,2.4));
        }
        vec3 glassFilter(uint v){return vec3(0.08)+0.85*linearAlbedo(v);}
        #if IL_TRACE
        vec3 traceRay(vec3 origin,vec3 direction) {
            ivec3 cell=ivec3(floor(origin));
            if(!emptyPoint(origin))return vec3(0.0);
            ivec3 stepCell=ivec3(sign(direction));
            vec3 delta=1.0/max(abs(direction),vec3(1e-6));
            vec3 boundary=vec3(cell)+vec3(max(stepCell,ivec3(0)));
            vec3 next=abs(boundary-origin)*delta;
            if(abs(direction.x)<1e-6)next.x=1e8;
            if(abs(direction.y)<1e-6)next.y=1e8;
            if(abs(direction.z)<1e-6)next.z=1e8;
            vec3 transmission=vec3(1.0);
            uint initial=materialAt(cell);
            if(fixture(initial)){
                float t;vec3 n;
                if(fixtureHit(initial,cell,origin,direction,0.0,min(rayRange,min(next.x,min(next.y,next.z))),t,n))
                    return fixtureEmission(initial,cell,origin+direction*t,n);
            }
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
                if(fixture(m)){
                    float hitT;vec3 hitN;
                    if(!fixtureHit(m,cell,origin,direction,t,min(rayRange,min(next.x,min(next.y,next.z))),hitT,hitN))continue;
                    return transmission*fixtureEmission(m,cell,origin+direction*hitT,hitN);
                }
                if(kind(m)==1u){
                    vec3 incoming=sampleField(vec3(previous)+vec3(0.5)).rgb;
                    return transmission*incoming*linearAlbedo(m)/(1.0+0.12*t*t);
                }
            }
            return vec3(0.0);
        }
        #endif
        """;
}
