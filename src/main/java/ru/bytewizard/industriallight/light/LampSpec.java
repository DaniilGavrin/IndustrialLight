package ru.bytewizard.industriallight.light;

/** Server-owned fixture settings. Beam is the full opening angle in degrees. */
public record LampSpec(int power,int color,int range,int beam) {
    public LampSpec{
        power=Math.max(0,Math.min(15,power));
        color&=0xffffff;
        range=Math.max(4,Math.min(16,range));
        beam=Math.max(30,Math.min(170,beam));
    }
    public static LampSpec defaults(int power){return new LampSpec(power,0xffffff,16,168);}
    public int linearColor(){return LightMath.sourceColor(color);}
    public boolean emitting(){return power>0&&color!=0;}
}
