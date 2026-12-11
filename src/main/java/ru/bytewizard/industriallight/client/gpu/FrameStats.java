package ru.bytewizard.industriallight.client.gpu;

import java.util.Arrays;
import java.util.Locale;

/** Wall-clock intervals between world-render events, bounded to the last 240 samples. */
final class FrameStats {
    private final double[] samples=new double[240];
    private int count,cursor;
    private long previous;
    private double smoothed;
    void reset(){count=cursor=0;previous=0;smoothed=0;}
    void pause(){previous=0;}
    void record(long now){
        long delta=now-previous;
        if(previous!=0&&delta>0){
            samples[cursor]=delta/1e6;
            smoothed=smoothed==0?samples[cursor]:smoothed*.95+samples[cursor]*.05;
            cursor=(cursor+1)%samples.length;count=Math.min(count+1,samples.length);
        }
        previous=now;
    }
    double smoothedMillis(){return smoothed;}
    String status(){
        if(count==0)return "frame stats=warming up";
        double[] a=Arrays.copyOf(samples,count);Arrays.sort(a);
        double total=0;for(double v:a)total+=v;
        return String.format(Locale.ROOT,"frame samples=%d, avg FPS=%.1f, p50/p95/p99=%.2f/%.2f/%.2f ms",
            count,1000.0*count/total,a[(int)Math.ceil(count*.50)-1],a[(int)Math.ceil(count*.95)-1],a[(int)Math.ceil(count*.99)-1]);
    }
}
