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
        #endif
        """;
}
