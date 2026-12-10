package ru.bytewizard.industriallight.light;
public final class LightMathCheck {
    private static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    public static void main(String[] args){
        check(LightMath.level(LightMath.pack(1,0xffffff))==15,"maximum");
        check(LightMath.pack(0,0xffffff)==0,"off");
        check(LightMath.intensity(0,-1,0,15,16)==0,"above source");
        check(LightMath.intensity(0,16,0,15,16)==0,"range");
        check(LightMath.intensity(0,2,0,15,16)>LightMath.intensity(0,8,0,15,16),"attenuation");
        check(LightMath.intensity(0,4,0,15,16)>LightMath.intensity(10,4,0,15,16),"beam falloff");
        check(LightMath.level(LightMath.pack(LightMath.intensity(0,1,0,8,16),0xffffff))==8,"power");
        check(LightMath.merge(0x0fff0000,0x0a00ff00)==0x0fffff00,"overlap");
        System.out.println("LightMath checks passed");
    }
}
