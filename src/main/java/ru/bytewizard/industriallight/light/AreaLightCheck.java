package ru.bytewizard.industriallight.light;

/** Standalone regression test; no game or rendering dependencies. */
public final class AreaLightCheck {
    private static void check(boolean yes,String label){if(!yes)throw new AssertionError(label);}
    public static void verify(){
        for(int quality:new int[]{1,5}){
            int count=DiffuseAreaLight.samples(quality);double sum=0;
            for(int i=0;i<count;i++){
                check(Math.abs(DiffuseAreaLight.along(i,count))<.4375,"inside emitter length");
                check(Math.abs(DiffuseAreaLight.across(i,count))<.125,"inside emitter width");
                sum+=DiffuseAreaLight.weight(i,count);
            }
            check(Math.abs(sum-1)<1e-12,"normalized area energy");
        }
        for(int beam=30;beam<=170;beam++){
            double previous=1;
            for(int i=0;i<=1600;i++){
                double distance=i/100.0;
                double v=DiffuseAreaLight.intensity(distance,0,0,15,16,beam);
                check(v>=0&&v<=previous+1e-12,"smooth lateral falloff");
                previous=v;
            }
            check(DiffuseAreaLight.intensity(0,-.01,0,15,16,beam)==0,"opaque back");
        }
        check(DiffuseAreaLight.intensity(4,.05,0,15,16,170)>.35,"near-ceiling side light");
        check(DiffuseAreaLight.intensity(4,.05,0,15,16,170)>DiffuseAreaLight.intensity(4,.05,0,15,16,30),"beam controls side spread");
        check(DiffuseAreaLight.intensity(0,1,0,0,16,170)==0,"off");
        int purple=LightMath.pack(1,LightMath.sourceColor(0xaa55ff));
        java.util.List<int[]> inputs=new java.util.ArrayList<>();
        for(int i=0;i<31;i++){int[] a=new int[4096];a[0]=purple;inputs.add(a);}
        int merged=LightMath.combineSections(inputs)[0];
        check(merged==purple,"31 equal purple lights retain hue");
        check(LightMath.add(purple,purple)==purple,"linked area hue");
        int[] white=new int[4096];white[0]=LightMath.pack(1,0xffffff);inputs.add(white);
        int[] first=LightMath.combineSections(inputs);java.util.Collections.reverse(inputs);
        check(java.util.Arrays.equals(first,LightMath.combineSections(inputs)),"order independent");
        System.out.println("Diffuse area optics, lateral falloff and RGB overlap checks passed");
    }
    public static void main(String[] args){verify();}
}
