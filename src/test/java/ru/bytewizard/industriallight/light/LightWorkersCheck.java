package ru.bytewizard.industriallight.light;

import java.util.*;
import java.util.concurrent.TimeUnit;
public final class LightWorkersCheck {
    private static void check(boolean yes,String label){if(!yes)throw new AssertionError(label);}
    private static void await(LightWorkers.Job job)throws InterruptedException{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
        while(!job.done()&&System.nanoTime()<deadline)Thread.sleep(1);
        check(job.done(),"worker timeout");
    }
    public static void main(String[] args)throws Exception{
        if(!LightWorkers.enabled()){System.out.println("workers disabled");return;}
        Random random=new Random(31);
        BounceGrid grid=new BounceGrid(35,23,35);
        for(int i=0;i<grid.material.length;i++){
            grid.material[i]=random.nextInt(7)==0?0x01ffffff:0;
            grid.direct[i]=random.nextInt(4)==0?LightMath.pack(random.nextDouble(),0xaa55ff):0;
        }
        var transport=grid.new Transport(6);
        int[] incoming=grid.direct;
        long serialNs=0,workerNs=0;
        for(int b=0;b<4;b++){
            final int[] input=incoming;
            int[] expected=new int[input.length];long t=System.nanoTime();
            for(int i=0;i<expected.length;i++)expected[i]=grid.gather(i,input,6);
            serialNs+=System.nanoTime()-t;
            var job=LightWorkers.submit(input.length,i->transport.gather(i,input));
            check(job!=null,"submission");await(job);
            check(Arrays.equals(expected,job.result()),"parallel bounce differs");
            workerNs+=(long)(job.millis()*1e6);incoming=job.result();
        }
        // Additional scenes include colored glass, metal and unknown geometry.
        for(int scene=0;scene<6;scene++){
            BounceGrid g=new BounceGrid(17,11,17);
            for(int i=0;i<g.material.length;i++){
                int m=random.nextInt(16);
                g.material[i]=m<2?0x03aaff33:m<4?0x058090a0:m==4?0x02000000:m<7?0x01ff6655:0;
                g.direct[i]=random.nextInt(4)==0?LightMath.pack(random.nextDouble(),0xff55aa):0;
            }
            var cache=g.new Transport(6);int[] in=g.direct;
            for(int b=0;b<4;b++){
                int[] next=new int[in.length];
                for(int i=0;i<next.length;i++){
                    next[i]=cache.gather(i,in);
                    check(next[i]==g.gather(i,in,6),"cached transport differs");
                }
                in=next;
            }
        }
        // Verify that later slices cannot publish a noncontiguous prefix, and
        // all ready values have the expected visibility after release.
        var latch=new java.util.concurrent.CountDownLatch(1);
        var prefix=LightWorkers.submit(4096,true,i->{
            if(i==0)try{if(!latch.await(5,TimeUnit.SECONDS))throw new IllegalStateException("test latch timeout");}
            catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
            return i*3;
        });
        check(prefix!=null,"prefix submission");
        try{Thread.sleep(10);check(prefix.readyPrefix()==0,"out-of-order prefix");}finally{latch.countDown();}
        await(prefix);check(prefix.readyPrefix()==4096,"complete prefix");
        for(int i=0;i<4096;i++)check(prefix.readyValue(i)==i*3,"published value");
        var failure=LightWorkers.submit(4096,i->{throw new IllegalArgumentException("test");});
        check(failure!=null,"failure submission");await(failure);check(failure.failure()!=null,"worker failure not surfaced");check(failure.readyPrefix()==0,"failed slice published");
        var cancel=LightWorkers.submit(50000,i->i*i);check(cancel!=null,"cancel submission");cancel.cancel();await(cancel);
        boolean rejected=false;try{cancel.result();}catch(IllegalStateException e){rejected=true;}check(rejected,"cancelled output published");
        System.out.printf(Locale.ROOT,"PASS: four bit-exact parallel bounces; failure/cancellation; serial %.2f ms, worker %.2f ms%n",serialNs/1e6,workerNs/1e6);
    }
}
