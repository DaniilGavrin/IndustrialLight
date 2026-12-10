package ru.bytewizard.industriallight.light;

import java.util.*;

public final class LocalLightEditsCheck {
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static int index(int x,int y,int z,int w){return (y*w+z)*w+x;}
    public static void verify(){
        Random random=new Random(31);
        // Any actual emitter-to-target sample point lying inside a changed voxel
        // must be accepted by the conservative center-ray footprint.
        for(int i=0;i<100_000;i++){
            int tx=random.nextInt(35)-17,ty=-random.nextInt(17),tz=random.nextInt(35)-17;
            int sx=random.nextInt(3)-1,sz=random.nextInt(3)-1;
            double ax=sx+.5+(random.nextDouble()-.5)*.8,ay=FixtureOptics.ORIGIN,az=sz+.5+(random.nextDouble()-.5)*.8;
            double t=random.nextDouble();
            double x=ax+(tx+.5-ax)*t,y=ay+(ty+random.nextDouble()-ay)*t,z=az+(tz+.5-az)*t;
            check(LocalLightEdits.touches(tx,ty,tz,sx,sz,(int)Math.floor(x),(int)Math.floor(y),(int)Math.floor(z)),"sample footprint missed");
        }
        check(!LocalLightEdits.touches(0,-8,0,0,0,8,-2,8),"unrelated ray");
        int w=11,h=9,count=w*w*h,range=3;
        for(int round=0;round<30;round++){
            BounceGrid grid=new BounceGrid(w,h,w);
            for(int i=0;i<count;i++){
                grid.material[i]=random.nextInt(5)==0?0x01ffffff:0;
                grid.direct[i]=random.nextInt(4)==0?LightMath.pack(random.nextDouble(),0xffffff):0;
            }
            int[] oldIncoming=grid.direct.clone(),newIncoming=oldIncoming.clone();
            int[][] oldLayers=new int[3][count];
            for(int b=0;b<3;b++){
                for(int i=0;i<count;i++)oldLayers[b][i]=grid.gather(i,oldIncoming,range);
                oldIncoming=oldLayers[b];
            }
            BitSet material=new BitSet(count),changed=new BitSet(count);
            for(int j=0;j<3;j++){
                int i=random.nextInt(count);grid.material[i]=grid.material[i]==0?0x01ffffff:0;material.set(i);
                i=random.nextInt(count);newIncoming[i]=LightMath.pack(random.nextDouble(),0xff00ff);changed.set(i);
            }
            for(int b=0;b<3;b++){
                BitSet dirty=(BitSet)changed.clone();dirty.or(material);
                BitSet affected=LocalLightEdits.expand(dirty,w,h,range);
                int[] patched=oldLayers[b].clone();BitSet nextChanged=new BitSet(count);
                for(int i=affected.nextSetBit(0);i>=0;i=affected.nextSetBit(i+1)){
                    int v=grid.gather(i,newIncoming,range);
                    if(v!=patched[i]){patched[i]=v;nextChanged.set(i);}
                }
                for(int i=0;i<count;i++)check(patched[i]==grid.gather(i,newIncoming,range),"local bounce differs from full");
                newIncoming=patched;changed=nextChanged;
            }
        }
        BitSet one=new BitSet(count);one.set(index(5,4,5,w));
        check(LocalLightEdits.expand(one,w,h,1).cardinality()==27,"dilation extent");
        System.out.println("Local ray footprints and incremental GI equivalence checks passed");
    }
    public static void main(String[] args){verify();}
}
