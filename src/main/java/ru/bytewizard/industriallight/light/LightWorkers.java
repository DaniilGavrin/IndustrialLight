package ru.bytewizard.industriallight.light;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.IntUnaryOperator;

/** Pure CPU jobs only. No Minecraft world, source state, or OpenGL calls on workers.
 * Jobs own their output; the server consumes it only after the final atomic completion. */
public final class LightWorkers {
    private static final int CPUS=Runtime.getRuntime().availableProcessors();
    public static final int MAX=Math.max(0,Math.min(Math.max(0,CPUS-1),Integer.getInteger("industriallight.workers",Math.min(8,Math.max(0,CPUS-4)))));
    private static final int PARTS=8, QUEUE=64;
    private static final AtomicInteger THREAD_ID=new AtomicInteger();
    private static final ThreadPoolExecutor POOL=new ThreadPoolExecutor(
        Math.max(1,Math.min(4,MAX)),Math.max(1,Math.min(4,MAX)),10,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(QUEUE),r->{
            Thread t=new Thread(r,"IndustrialLight-CPU-"+THREAD_ID.incrementAndGet());
            t.setDaemon(true);t.setPriority(Thread.NORM_PRIORITY-1);return t;
        });
    private static long nextAdjustment;
    private static int target=Math.max(1,Math.min(4,MAX));
    static{POOL.allowCoreThreadTimeOut(true);}
    private LightWorkers(){}
    public static boolean enabled(){return MAX>0;}
    public static boolean available(){return enabled()&&POOL.getQueue().remainingCapacity()>=PARTS;}
    /** Slow increase, fast decrease. Never waits for workers to finish. */
    public static synchronized void adapt(double mspt){
        if(!enabled())return;
        long now=System.nanoTime();if(now<nextAdjustment)return;
        nextAdjustment=now+1_000_000_000L;
        int next=target;
        if(mspt>44)next=Math.max(1,target/2);
        else if(mspt<28&&POOL.getActiveCount()>=target)next=Math.min(MAX,target+1);
        if(next>target){POOL.setMaximumPoolSize(next);POOL.setCorePoolSize(next);}
        else if(next<target){POOL.setCorePoolSize(next);POOL.setMaximumPoolSize(next);}
        target=next;
    }
    public static String status(){return "workers="+(enabled()?target:0)+"/"+MAX+", worker active="+POOL.getActiveCount()+", worker queued="+POOL.getQueue().size();}
    public static final class Job {
        private final int[] output;
        private final AtomicInteger left;
        private final AtomicReference<Throwable> failure=new AtomicReference<>();
        private volatile boolean cancelled;
        private final long start=System.nanoTime();
        private volatile long finished;
        private Job(int count,int parts){output=new int[count];left=new AtomicInteger(parts);}
        public boolean done(){return left.get()==0;}
        public Throwable failure(){return failure.get();}
        public void cancel(){cancelled=true;}
        public int[] result(){
            if(!done()||cancelled||failure()!=null)throw new IllegalStateException("Job unavailable");
            return output;
        }
        public double millis(){return (finished-start)/1e6;}
        private void complete(){if(left.decrementAndGet()==0)finished=System.nanoTime();}
    }
    /** All slices admitted together, or no submission. Bounded queue and no caller-runs policy. */
    public static synchronized Job submit(int count,IntUnaryOperator compute){
        if(count<0)throw new IllegalArgumentException("negative work");
        if(!enabled())return null;
        int parts=Math.max(1,Math.min(PARTS,(count+511)/512));
        if(POOL.getQueue().remainingCapacity()<parts)return null;
        Job job=new Job(count,parts);
        for(int p=0;p<parts;p++){
            int from=(int)((long)count*p/parts),to=(int)((long)count*(p+1)/parts);
            POOL.execute(()->{
                try{
                    for(int i=from;i<to;i++){
                        if((i&63)==0&&(job.cancelled||job.failure()!=null))break;
                        if(job.cancelled)break;
                        job.output[i]=compute.applyAsInt(i);
                    }
                }catch(Throwable failure){job.failure.compareAndSet(null,failure);}
                finally{job.complete();}
            });
        }
        return job;
    }
}
