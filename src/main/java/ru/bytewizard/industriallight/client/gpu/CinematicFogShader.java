package ru.bytewizard.industriallight.client.gpu;

/** Camera-ray single scattering, independent of reflection/path history.
 * Uses the authoritative RGB field, not a second set of gameplay lights.
 * The phase approximation assumes the current ceiling-mounted diffusers. */
final class CinematicFogShader {
    private CinematicFogShader(){}
    static final String FRAGMENT="""
        #version 150
        #define IL_TRACE 0
        uniform usampler3D field;
        uniform usampler3D geometry;
        uniform ivec3 volumeOffset;
        uniform ivec2 fogExtent;
        uniform int fogSteps;
        uniform float fogDensity;
        uniform float fogStrength;
        uniform float fogAnisotropy;
        uniform float fogRange;
        out vec4 result;
        out float fogDepth;
        """+VoxelTraceGlsl.FUNCTIONS+SurfaceGeometryGlsl.FUNCTIONS+"""
        // Four-tap tetrahedral interpolation of the cell-centered light field.
        // RGB stays linear; solid cells carry zero light in the server field.
        vec3 fogLight(vec3 p){
            vec3 q=p-vec3(.5);
            ivec3 c=ivec3(floor(q));
            vec3 t=fract(q);
            ivec3 a,b;
            float hi,mid,lo;
            if(t.x>=t.y){
                if(t.y>=t.z){a=ivec3(1,0,0);b=ivec3(1,1,0);hi=t.x;mid=t.y;lo=t.z;}
                else if(t.x>=t.z){a=ivec3(1,0,0);b=ivec3(1,0,1);hi=t.x;mid=t.z;lo=t.y;}
                else{a=ivec3(0,0,1);b=ivec3(1,0,1);hi=t.z;mid=t.x;lo=t.y;}
            }else{
                if(t.x>=t.z){a=ivec3(0,1,0);b=ivec3(1,1,0);hi=t.y;mid=t.x;lo=t.z;}
                else if(t.y>=t.z){a=ivec3(0,1,0);b=ivec3(0,1,1);hi=t.y;mid=t.z;lo=t.x;}
                else{a=ivec3(0,0,1);b=ivec3(0,1,1);hi=t.z;mid=t.y;lo=t.x;}
            }
            return cellLight(c).rgb*(1.0-hi)+cellLight(c+a).rgb*(hi-mid)
                +cellLight(c+b).rgb*(mid-lo)+cellLight(c+ivec3(1)).rgb*lo;
        }
        // HG scaled by 4*pi; blend with isotropic diffuse/GI illumination.
        float phase(vec3 dir){
            float g=fogAnisotropy;
            float mu=clamp(dir.y,-1.0,1.0);
            float d=max(.04,1.0+g*g-2.0*g*mu);
            float hg=(1.0-g*g)/(d*sqrt(d));
            return mix(1.0,clamp(hg,.2,3.0),.55);
        }
        void main(){
            result=vec4(0,0,0,1);fogDepth=0.0;
            ivec2 pixel=clamp(ivec2(gl_FragCoord.xy/vec2(fogExtent)*vec2(extent)),ivec2(0),extent-1);
            float d=depthAt(pixel);
            vec3 endpoint=positionAt(pixel,min(d,.999999));
            if(any(isnan(endpoint))||any(isinf(endpoint)))return;
            float radial=length(endpoint);
            float distance=min(radial,fogRange);
            if(d>=.999999)distance=fogRange;
            fogDepth=distance;
            if(distance<.01||radial<.01||fogSteps<=0||fogDensity<=0.0)return;
            vec3 dir=endpoint/radial;
            int steps=min(fogSteps,max(1,int(ceil(distance/.65))));
            float ds=distance/float(steps);
            float extinction=exp(-fogDensity*ds);
            float transmittance=1.0;
            float angular=phase(dir);
            vec3 sum=vec3(0);
            // Deterministic midpoints; no temporal history or frame-dependent noise.
            for(int i=0;i<32;i++){
                if(i>=steps)break;
                vec3 p=cameraLocal+dir*(float(i)+.5)*ds;
                ivec3 c=ivec3(floor(p));
                if(!inside(c))break;
                uint m=materialAt(c);
                // Depth terminates opaque geometry; do not integrate fog inside solid,
                // glass or unstreamed voxels. Thin fixture air remains eligible.
                if(kind(m)!=0u&&!(fixture(m)&&!fixtureContains(m,p)))continue;
                vec3 light=fogLight(p);
                sum+=light*(transmittance*(1.0-extinction)*angular*fogStrength);
                transmittance*=extinction;
                if(transmittance<.005)break;
            }
            result=vec4(max(sum,vec3(0)),clamp(transmittance,0.0,1.0));
        }
        """;
}
