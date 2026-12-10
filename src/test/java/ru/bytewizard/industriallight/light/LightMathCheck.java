package ru.bytewizard.industriallight.light;
public final class LightMathCheck {
    private static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    public static void main(String[] args){
        check(LightMath.level(LightMath.pack(1,0xffffff))==15,"maximum");
        check(LightMath.pack(0,0xffffff)==0,"off");
        int weak=LightMath.packRadiance(.02,0,0);
        check(weak!=0&&LightMath.level(weak)==0,"weak radiance survives internal bounce");
        check(LightMath.quantizeRadiance(weak)==0,"weak radiance not published");
        check(LightMath.level(LightMath.addRadiance(weak,weak))==1,"weak reflections accumulate");
        check(FixtureOptics.intensity(0,.5,0,LampSpec.defaults(15))>.9,"air in same voxel below thin emitter");
        check(FixtureOptics.intensity(0,.95,0,LampSpec.defaults(15))==0,"no emission above diffuser");
        for(int i=0;i<5;i++)check(Math.abs(FixtureOptics.across(i))<.125&&Math.abs(FixtureOptics.along(i))<.4375,"samples inside diffuser");
        check(LampSpec.defaults(15).beam()==120,"default downward beam");
        check(LightMath.intensity(0,-1,0,15,16)==0,"above source");
        check(LightMath.intensity(0,16,0,15,16)==0,"range");
        check(LightMath.intensity(0,2,0,15,16)>LightMath.intensity(0,8,0,15,16),"attenuation");
        check(LightMath.intensity(0,4,0,15,16)>LightMath.intensity(10,4,0,15,16),"beam falloff");
        check(LightMath.level(LightMath.pack(LightMath.intensity(0,1,0,8,16),0xffffff))==8,"power");
        check(LightMath.merge(0x0fff0000,0x0a00ff00)==0x0fffff00,"overlap");
        check(LightMath.level(LightMath.add(0x08ffffff,0x08ffffff))==15,"saturated sum");
        BounceGrid grid=new BounceGrid(5,3,3);
        java.util.Arrays.fill(grid.material,0);
        int hit=grid.index(4,1,1),adj=grid.index(3,1,1),receiver=grid.index(2,1,1);
        grid.material[hit]=0x01ff0000;
        grid.direct[adj]=LightMath.pack(1,0xffffff);
        int reflected=grid.gather(receiver,grid.direct,6);
        check(LightMath.level(reflected)>0 && (reflected&0xffff)==0,"red diffuse bounce");
        check(grid.gather(grid.index(1,1,1),grid.direct,6)<reflected,"bounce falloff");
        grid.material[adj]=0x02000000;
        check(grid.gather(receiver,grid.direct,6)==0,"unknown blocks bounce");
        grid.material[receiver]=0x01808080;
        check(grid.gather(receiver,grid.direct,6)==0,"solid cannot receive light");
        BounceGrid diagonal=new BounceGrid(5,5,3);
        java.util.Arrays.fill(diagonal.material,0);
        int target=diagonal.index(1,1,1),wall=diagonal.index(3,3,1),lit=diagonal.index(2,2,1);
        diagonal.material[wall]=0x01ffffff;diagonal.direct[lit]=LightMath.pack(1,0xffffff);
        check(LightMath.level(diagonal.gather(target,diagonal.direct,6))>0,"diagonal diffuse bounce");
        diagonal.material[diagonal.index(2,1,1)]=0x02000000;
        check(diagonal.gather(target,diagonal.direct,6)==0,"diagonal blocked corner");
        diagonal.material[diagonal.index(2,1,1)]=0;
        diagonal.material[diagonal.index(1,2,1)]=0x01808080;
        check(diagonal.gather(target,diagonal.direct,6)==0,"diagonal solid corner");
        check(VolumeLayout.slot(-1,5)==4,"negative section");
        check(VolumeLayout.physical(16,-2,5)==VolumeLayout.physical(0,-1,5),"overlap stays in place");
        check(VolumeLayout.physical(79,4,5)==63,"wrap at end");
        for(int origin=-9;origin<=9;origin++)for(int i=0;i<80;i++)
            check(VolumeLayout.physical(i,origin,5)==Math.floorMod(origin*16+i,80),"ring address");
        check(LightMath.sourceColor(0x800000)==0xff0000,"hue normalization");
        check(LightMath.level(LightMath.pack(.8,LightMath.sourceColor(0x800000)))==12,"colored light power");
        check(LightMath.intensity(8,4,0,15,16,40)==0,"narrow cone");
        check(LightMath.intensity(8,4,0,15,16,168)>0,"wide cone");
        check(new LampSpec(99,0xffffff,99,5).equals(new LampSpec(15,0xffffff,16,30)),"bounded lamp settings");
        int white=LightMath.pack(1,0xffffff);
        int through=LightMath.filter(white,0x03ff0000);
        check(LightMath.level(through)>0&&LightMath.level(through)<15,"glass attenuation");
        check(((through>>>16)&255)>(through&255)*5,"colored transmission");
        check(Math.abs(LightMath.exitCell(.5,.5,.5,4,0,0,1,0,0)-.375)<1e-9,"positive voxel exit");
        check(Math.abs(LightMath.exitCell(-.5,.5,.5,-4,0,0,-2,0,0)-.375)<1e-9,"negative voxel exit");
        grid.material[receiver]=0;grid.material[adj]=0x03ffffff;
        check(LightMath.level(grid.gather(receiver,grid.direct,6))>0,"transparent bounce path");
        int[] cells=new int[4096];java.util.Arrays.fill(cells,100,150,white);
        var runs=ru.bytewizard.industriallight.network.SectionRuns.encode(cells);
        check(runs.length==6&&ru.bytewizard.industriallight.network.SectionRuns.useRle(runs.length/2),"sparse RLE");
        check(java.util.Arrays.equals(cells,ru.bytewizard.industriallight.network.SectionRuns.decode(runs)),"RLE round trip");
        for(int i=0;i<cells.length;i++)cells[i]=(i&1)==0?white:0;
        check(!ru.bytewizard.industriallight.network.SectionRuns.useRle(ru.bytewizard.industriallight.network.SectionRuns.runs(cells)),"dense fallback");
        boolean rejected=false;try{ru.bytewizard.industriallight.network.SectionRuns.decode(new int[]{4097,0});}catch(IllegalArgumentException ex){rejected=true;}
        check(rejected,"malformed RLE rejected");
        // Adjacent nibble order, vanilla preservation, and section-edge mapping.
        byte[] nibbles=new byte[2048];nibbles[0]=(byte)0x93;
        int[] overlay=new int[4096];overlay[0]=LightMath.pack(.8,0xffffff);overlay[1]=LightMath.pack(.2,0xffffff);
        overlay[4095]=LightMath.pack(1,0xffffff);
        BlockLightNibbles.overlay(nibbles,overlay);
        check((nibbles[0]&255)==0x9c,"max of vanilla and industrial, two adjacent cells");
        check((nibbles[2047]&255)==0xf0,"last section cell");
        check(nibbles[1]==0&&LightMath.level(overlay[0])==12,"no leakage or source mutation");
        for(int size:new int[]{5,7,9})for(int origin=-9;origin<=9;origin++)for(int i=0;i<size*16;i++)
            check(VolumeLayout.physical(i,origin,size)==Math.floorMod(origin*16+i,size*16),"configurable ring address");
        int[] order=DirectOrder.nearestFirst(35,17,i->i%3!=0);
        boolean[] seen=new boolean[35*35*17];int last=-1;
        for(int i:order){
            int x=i%35-17,z=i/35%35-17,y=i/(35*35),distance=x*x+y*y+z*z;
            check(!seen[i]&&i%3!=0&&distance>=last,"near-first direct cell scheduling");
            seen[i]=true;last=distance;
        }
        for(int i=0;i<seen.length;i++)check(seen[i]==(i%3!=0),"no missing direct cells");
        AreaLightCheck.verify();
        LocalLightEditsCheck.verify();
        System.out.println("LightMath, BounceGrid, VolumeLayout, LampSpec, transmission, SectionRuns, BlockLightNibbles and DirectOrder checks passed");
    }
}
