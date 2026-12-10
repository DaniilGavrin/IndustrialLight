package ru.bytewizard.industriallight.light;

import java.util.Arrays;
import java.util.function.IntPredicate;

/** Process cells near the emitter first, including across section boundaries. */
public final class DirectOrder {
    private DirectOrder(){}
    public static int[] nearestFirst(int width,int height,IntPredicate included){
        int radius=width/2;
        long[] keys=new long[width*width*height];
        int count=0;
        for(int i=0;i<keys.length;i++){
            if(!included.test(i))continue;
            int x=i%width-radius,z=i/width%width-radius,y=i/(width*width);
            int distance=x*x+y*y+z*z;
            keys[count++]=((long)distance<<32)|(i&0xffffffffL);
        }
        Arrays.sort(keys,0,count);
        int[] result=new int[count];
        for(int i=0;i<count;i++)result[i]=(int)keys[i];
        return result;
    }
}
