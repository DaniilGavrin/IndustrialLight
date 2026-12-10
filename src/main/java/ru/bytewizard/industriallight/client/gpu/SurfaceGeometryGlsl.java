package ru.bytewizard.industriallight.client.gpu;

/** Shared full-resolution depth reconstruction and face-aware field sampling. */
final class SurfaceGeometryGlsl {
    private SurfaceGeometryGlsl(){}
    static final String FUNCTIONS="""
        uniform sampler2D sceneDepth;
        uniform mat4 inverseViewProjection;
        uniform vec3 cameraLocal;
        uniform ivec2 extent;

        vec3 positionAt(ivec2 pixel,float d) {
            vec2 uv=(vec2(pixel)+0.5)/vec2(extent);
            vec4 p=inverseViewProjection*vec4(uv*2.0-1.0,d*2.0-1.0,1.0);
            return p.xyz/p.w;
        }
        bool validPosition(vec3 p){return !any(isnan(p))&&!any(isinf(p))&&length(p)<=128.0;}
        float depthAt(ivec2 pixel){return texelFetch(sceneDepth,clamp(pixel,ivec2(0),extent-1),0).r;}
        // Choose the closer depth neighbour on each axis instead of quad derivatives across silhouettes.
        vec3 axisDelta(ivec2 pixel,ivec2 axis,float d,vec3 p){
            ivec2 lo=max(pixel-axis,ivec2(0)),hi=min(pixel+axis,extent-1);
            float a=depthAt(lo),b=depthAt(hi);
            bool va=any(notEqual(lo,pixel))&&a<0.999999;
            bool vb=any(notEqual(hi,pixel))&&b<0.999999;
            if(!va&&!vb)return vec3(0);
            if(va&&(!vb||abs(a-d)<abs(b-d)))return p-positionAt(lo,a);
            return positionAt(hi,b)-p;
        }
        vec3 normalFromDeltas(vec3 p,vec3 dx,vec3 dy){
            vec3 n=cross(dx,dy);
            float l=dot(n,n);
            if(l<1e-14||any(isnan(n))||any(isinf(n)))return vec3(0);
            n*=inversesqrt(l);
            if(dot(n,-p)<0.0)n=-n;
            // Do not mix across large depth jumps. Snap almost planar voxel faces only.
            float limit=max(0.18,length(p)*0.035);
            if(length(dx)>limit||length(dy)>limit)return vec3(0);
            vec3 a=abs(n);
            if(max(a.x,max(a.y,a.z))>0.985){
                if(a.x>=a.y&&a.x>=a.z)return vec3(sign(n.x),0,0);
                if(a.y>=a.z)return vec3(0,sign(n.y),0);
                return vec3(0,0,sign(n.z));
            }
            return n;
        }
        vec3 normalAt(ivec2 pixel,float d,vec3 p){
            return normalFromDeltas(p,axisDelta(pixel,ivec2(1,0),d,p),axisDelta(pixel,ivec2(0,1),d,p));
        }
        vec3 verifiedNormal(vec3 p,vec3 n,bool geometryReady);
        vec3 fastNormal(ivec2 pixel,float d,vec3 p,vec3 dx,vec3 dy,bool geometryReady){
            // Flat, continuous quads use the cheap derivative path. Silhouettes and image edges use one-sided depth.
            float limit=max(.025,length(p)*.009);
            bool edge=any(equal(pixel,ivec2(0)))||any(equal(pixel,extent-1));
            if(!edge&&length(dx)<limit&&length(dy)<limit){
                vec3 n=normalFromDeltas(p,dx,dy);
                if(max(abs(n.x),max(abs(n.y),abs(n.z)))>.985){
                    // Reject snapped derivatives which disagree with the actual voxel plane.
                    // This avoids selecting a neighbouring block on silhouette/edge pixels.
                    vec3 surface=p+cameraLocal;
                    float planeError=abs(dot(surface-round(surface),n));
                    if(!geometryReady||planeError<.018)return n;
                }
            }
            return verifiedNormal(p,normalAt(pixel,d,p),geometryReady);
        }
        // Use the known voxel face only when its occupied/air neighbours and plane agree.
        // On thin, partial, dynamic or ambiguous geometry retain the depth-derived normal.
        vec3 verifiedNormal(vec3 p,vec3 n,bool geometryReady){
            if(!geometryReady)return n;
            vec3 surface=p+cameraLocal,nearest=round(surface);
            vec3 a=abs(n);
            if(max(a.x,max(a.y,a.z))>.985){
                uint k=kind(materialAt(ivec3(floor(surface-n*.06))));
                uint outside=kind(materialAt(ivec3(floor(surface+n*.06))));
                if(k==1u&&outside==0u)return n;
            }
            vec3 best=vec3(0);float score=0.0;
            for(int i=0;i<3;i++){
                if(abs(surface[i]-nearest[i])>.018)continue;
                vec3 candidate=vec3(0);candidate[i]=p[i]>0.0?-1.0:1.0;
                uint k=kind(materialAt(ivec3(floor(surface-candidate*.06))));
                uint outside=kind(materialAt(ivec3(floor(surface+candidate*.06))));
                if(k!=1u||outside!=0u)continue;
                float s=abs(p[i])/max(length(p),.001);
                if(dot(n,n)>.5)s*=.25+.75*max(0.0,dot(n,candidate));
                if(s>score){score=s;best=candidate;}
            }
            return score>.20?best:n;
        }
        float signature(uint material){
            // Exact small integer representable in RGBA16F; hash collision remains possible.
            return float(1u+((material^(material>>10u)^(material>>20u))&1023u));
        }
        vec4 cellLight(ivec3 cell){
            if(!inside(cell))return vec4(0);
            uint v=texelFetch(field,physical(cell),0).r;
            return vec4(unpackRgb(v),float(v>>24u)/15.0);
        }
        bool freeCell(ivec3 cell,float localY){
            uint m=materialAt(cell),k=kind(m);
            // The ceiling fixture does not occupy its entire voxel. Its lower
            // air space participates in interpolation, never the metal housing.
            return k==0u||k==3u||(fixture(m)&&localY<.875);
        }
        // Interpolate only along the visible face, never through its normal into the wall.
        // Unknown/solid neighbours contribute zero, and diagonal taps cannot cross two blocked sides.
        vec4 faceLight(vec3 surface,vec3 n,bool geometryReady){
            vec3 p=surface+n*0.16;
            ivec3 anchor=ivec3(floor(p));
            vec4 nearest=cellLight(anchor);
            vec3 a=abs(n);
            if(max(a.x,max(a.y,a.z))<0.985)return nearest;
            if(!geometryReady)return nearest;
            ivec3 u,v;
            if(a.x>0.985){u=ivec3(0,1,0);v=ivec3(0,0,1);}
            else if(a.y>0.985){u=ivec3(1,0,0);v=ivec3(0,0,1);}
            else{u=ivec3(1,0,0);v=ivec3(0,1,0);}
            vec3 q=p-(vec3(anchor)+vec3(0.5));
            float du=dot(q,vec3(u)),dv=dot(q,vec3(v));
            u*=du<0.0?-1:1;v*=dv<0.0?-1:1;
            float wu=abs(du),wv=abs(dv);
            vec4 lu=cellLight(anchor+u),lv=cellLight(anchor+v),ld=cellLight(anchor+u+v);
            if(max(max(nearest.a,lu.a),max(lv.a,ld.a))<=0.0)return vec4(0);
            float localY=fract(p.y);
            if(!freeCell(anchor,localY))return nearest;
            bool okU=freeCell(anchor+u,localY),okV=freeCell(anchor+v,localY);
            bool okD=okU&&okV&&freeCell(anchor+u+v,localY);
            // Solid/unknown taps are invalid, not black light samples. Real free dark taps
            // still contribute their zero. Normalize the remaining weights at geometry edges.
            float a0=(1.0-wu)*(1.0-wv),a1=okU?wu*(1.0-wv):0.0;
            float a2=okV?(1.0-wu)*wv:0.0,a3=okD?wu*wv:0.0;
            return (nearest*a0+lu*a1+lv*a2+ld*a3)/max(a0+a1+a2+a3,.001);
        }
        vec3 fixtureLight(vec3 surface,vec3 normal){
            ivec3 block=ivec3(floor(surface-normal*.02));
            return fixtureEmission(materialAt(block),block,surface,normal);
        }
        vec4 fallbackLight(vec3 surface,vec3 p){
            vec3 q=surface-normalize(p)*.035;
            // Do not sample through opaque or unknown geometry, even at a broken depth edge.
            ivec3 cell=ivec3(floor(q));
            // Unknown geometry is not proof of an occluder for the already
            // rendered camera-visible surface. Keep authoritative color during streaming.
            uint m=materialAt(cell);
            return (emptyPoint(q)||(inside(cell)&&kind(m)==2u))?sampleField(q):vec4(0);
        }
        vec3 toLinear(vec3 c){
            c=max(c,vec3(0));
            return mix(c/12.92,pow((c+0.055)/1.055,vec3(2.4)),step(vec3(0.04045),c));
        }
        vec3 toSrgb(vec3 c){
            c=clamp(c,0.0,1.0);
            return mix(12.92*c,1.055*pow(c,vec3(1.0/2.4))-0.055,step(vec3(0.0031308),c));
        }
        """;
}
