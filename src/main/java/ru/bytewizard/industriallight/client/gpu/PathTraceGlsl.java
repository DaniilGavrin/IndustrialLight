package ru.bytewizard.industriallight.client.gpu;

/** Bounded stochastic voxel paths, terminated by the authoritative cached light field.
 * No standalone full-scene path-traced renderer. Surface albedo/UVs are approximate.
 */
final class PathTraceGlsl {
    private PathTraceGlsl(){}
    static final String FUNCTIONS="""
        #if IL_PATH
        uniform int pathBounces;
        uniform int diffuseCache;
        struct Hit { vec3 p; vec3 n; vec3 transmission; uint material; ivec3 cell; float distance; };
        bool hitVoxel(vec3 origin,vec3 direction,out Hit hit){
            ivec3 cell=ivec3(floor(origin));
            if(!emptyPoint(origin))return false;
            ivec3 s=ivec3(sign(direction));
            vec3 delta=1.0/max(abs(direction),vec3(1e-6));
            vec3 next=abs(vec3(cell)+vec3(max(s,ivec3(0)))-origin)*delta;
            if(abs(direction.x)<1e-6)next.x=1e8;
            if(abs(direction.y)<1e-6)next.y=1e8;
            if(abs(direction.z)<1e-6)next.z=1e8;
            vec3 transmission=vec3(1);
            uint initial=materialAt(cell);
            if(fixture(initial)){
                float t;vec3 n;
                if(fixtureHit(initial,cell,origin,direction,0.0,min(rayRange,min(next.x,min(next.y,next.z))),t,n)){
                    hit.p=origin+direction*t;hit.n=n;hit.cell=cell;hit.material=initial;hit.transmission=transmission;hit.distance=t;return true;
                }
            }
            for(int i=0;i<32;i++){
                float t;vec3 n;
                if(next.x<=next.y&&next.x<=next.z){t=next.x;next.x+=delta.x;cell.x+=s.x;n=vec3(-s.x,0,0);}
                else if(next.y<=next.z){t=next.y;next.y+=delta.y;cell.y+=s.y;n=vec3(0,-s.y,0);}
                else{t=next.z;next.z+=delta.z;cell.z+=s.z;n=vec3(0,0,-s.z);}
                if(t>rayRange||!inside(cell))return false;
                uint material=materialAt(cell),k=kind(material);
                if(k==2u)return false;
                if(k==3u){transmission*=glassFilter(material);continue;}
                if(fixture(material)){
                    float hitT;vec3 hitN;
                    if(!fixtureHit(material,cell,origin,direction,t,min(rayRange,min(next.x,min(next.y,next.z))),hitT,hitN))continue;
                    t=hitT;n=hitN;
                }
                if(k==1u){
                    hit.p=origin+direction*t;hit.n=n;hit.cell=cell;hit.material=material;
                    hit.transmission=transmission;hit.distance=t;return true;
                }
            }
            return false;
        }
        float randomPath(inout uint rng){
            rng^=rng<<13u;rng^=rng>>17u;rng^=rng<<5u;
            return float(rng&0x00ffffffu)/16777216.0;
        }
        vec3 hemisphere(vec3 n,float u,float v){
            vec3 t=normalize(cross(abs(n.y)<.95?vec3(0,1,0):vec3(1,0,0),n));
            vec3 b=cross(n,t);float a=6.2831853*v;
            return normalize(n*sqrt(1.0-u)+sqrt(u)*(t*cos(a)+b*sin(a)));
        }
        vec3 fresnelPbr(Pbr m,vec3 n,vec3 v){
            vec3 f0=mix(vec3(m.f0),m.albedo,m.metal);
            return f0+(vec3(1)-f0)*pow(1.0-clamp(dot(n,v),0.0,1.0),5.0);
        }
        vec3 bounceDirection(Pbr m,vec3 geometric,vec3 view,inout uint rng,out vec3 weight){
            vec3 n=m.normal;
            if(dot(n,geometric)<.25)n=geometric;
            vec3 f=fresnelPbr(m,n,view);
            float spec=clamp(max(f.r,max(f.g,f.b)),.08,.92);
            if(randomPath(rng)<spec){
                vec3 ideal=reflect(-view,n);
                float u=randomPath(rng);float v=randomPath(rng);
                vec3 spread=hemisphere(n,u,v);
                vec3 dir=normalize(mix(ideal,spread,m.rough*m.rough));
                weight=min(f/spec,vec3(1.0));
                if(dot(dir,geometric)<=.001){weight=vec3(0);return geometric;}
                return dir;
            }
            float u=randomPath(rng);float v=randomPath(rng);
            vec3 dir=hemisphere(n,u,v);
            weight=min((vec3(1)-f)*m.albedo*(1.0-m.metal)*m.ao/(1.0-spec),vec3(1.0));
            if(dot(dir,geometric)<=.001){weight=vec3(0);return geometric;}
            return dir;
        }
        vec3 cachedPath(vec3 origin,vec3 geometric,vec3 view,Pbr first,uint seed){
            vec3 throughput=vec3(1),weight,dir;
            Pbr m=first;vec3 n=geometric;
            for(int bounce=0;bounce<4;bounce++){
                if(bounce>=pathBounces)return vec3(0);
                dir=bounceDirection(m,n,view,seed,weight);throughput*=weight;
                if(max(throughput.r,max(throughput.g,throughput.b))<.005)return vec3(0);
                Hit hit;if(!hitVoxel(origin,dir,hit))return vec3(0);
                throughput*=hit.transmission;
                if(fixture(hit.material))return throughput*fixtureEmission(hit.material,hit.cell,hit.p,hit.n);
                m=materialSample(hit.material,hit.cell,hit.p,hit.n);
                origin=hit.p+hit.n*.012;n=hit.n;view=-dir;
                // The server cache already includes diffuse GI. Use it once as the terminal radiance,
                // rather than adding that same diffuse contribution at every path segment.
                if(bounce+1>=pathBounces)
                    return throughput*m.albedo*(1.0-m.metal)*m.ao*sampleField(origin).rgb;
                // The authoritative field already contains a world-space diffuse solution.
                // Terminate on a lit rough dielectric hit rather than retrace the same diffuse
                // transport each frame. Dark hits and glossy/metal paths continue normally.
                if(diffuseCache!=0&&m.metal<.1&&m.rough>=.65){
                    vec3 cached=sampleField(origin).rgb;
                    if(max(cached.r,max(cached.g,cached.b))>0.0)
                        return throughput*m.albedo*(1.0-m.metal)*m.ao*cached;
                }
            }
            return vec3(0);
        }
        vec3 pathEstimate(vec3 origin,vec3 normal,vec3 view,Pbr material,vec4 light,ivec2 pixel,int frame,int samples){
            vec3 sum=vec3(0);
            uint seed=(uint(pixel.x)+1u)*1973u+(uint(pixel.y)+1u)*9277u+(uint(frame)+1u)*26699u;
            seed|=1u;
            for(int i=0;i<4;i++){
                if(i>=samples)break;
                uint s=seed+uint(i)*104729u;
                sum+=cachedPath(origin,normal,view,material,s);
            }
            // Conservative local energy envelope: visual secondary detail is not new gameplay light.
            return min(sum/max(float(samples),1.0),vec3(light.a))*0.30;
        }
        #endif
        """;
}
