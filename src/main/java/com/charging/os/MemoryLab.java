package com.charging.os;

import java.util.*;
import static com.charging.os.Simulation.Policy;

/** 单 CPU 轮转、单磁盘 FCFS 的离散时间模型。每拍 100 ns，调页占用磁盘 20 拍。 */
final class MemoryLab {
    static final int WINDOW=100, IO_TICKS=20, MAX_JOBS=8, MAX_FRAMES=32;
    enum Scope {
        LOCAL("局部置换"), GLOBAL("全局置换");
        final String label;
        Scope(String label) { this.label=label; }
        @Override public String toString() { return label; }
    }
    enum Pattern {
        LOOP("循环"), HOT("热点"), RANDOM("随机"), SCAN("顺序扫描");
        final String label;
        Pattern(String label) { this.label=label; }
        @Override public String toString() { return label; }
    }

    static final class Job {
        final int id, pages;
        final Pattern pattern;
        final List<Integer> addresses;
        final Random random;
        private final int[] recent=new int[16];
        private final int[] frequencies=new int[64];
        int page, working, quota, resident;
        long attempts, completed, faults, blockedTicks, visited;
        boolean suspended, blocked, retry;

        Job(int id,Pattern pattern,int pages,List<Integer> addresses) {
            this.id=id;
            this.pattern=pattern;
            this.pages=pages;
            this.addresses=List.copyOf(addresses);
            random=new Random(42L+id);
            page=nextPage();
        }
        // 缺页阻塞和重试期间 completed 不变，序列只在访问成功后推进。
        int address() { return addresses.get((int)(completed%addresses.size())); }
        String mode() { return addresses.isEmpty()?pattern.toString():"手工"; }
        private int nextPage() {
            if (!addresses.isEmpty()) return address()>>10;
            return switch (pattern) {
                case LOOP -> (int)(completed%pages);
                case SCAN -> (int)((completed/4)%pages);
                case RANDOM -> random.nextInt(pages);
                case HOT -> random.nextInt(100)<85 ? random.nextInt(2) : random.nextInt(pages);
            };
        }
        private void reference() {
            int index=(int)(attempts%recent.length);
            if (attempts>=recent.length && --frequencies[recent[index]]==0) working--;
            recent[index]=page;
            if (frequencies[page]++==0) working++;
            attempts++;
        }
        String name() { return "P"+id; }
        double rate() { return attempts==0?0:100.0*faults/attempts; }
    }

    record Frame(Job owner,int page,long loaded,long used) {
        boolean pinned() { return owner.retry && owner.page==page; }
        String label() { return owner.name()+" · "+page; }
    }
    record Sample(long tick,int active,int capacity,int demand,int cpu,int disk,int attempts,
                  int faults,int completed,int cross,boolean stressed,boolean automatic,Scope scope,Policy policy) {
        double rate() { return attempts==0?0:100.0*faults/attempts; }
    }

    final List<Job> jobs=new ArrayList<>();
    final Deque<Job> disk=new ArrayDeque<>();
    final Deque<String> events=new ArrayDeque<>();
    final List<Sample> samples=new ArrayList<>();
    Frame[] frames=new Frame[12];
    Scope scope=Scope.LOCAL;
    Policy policy=Policy.LRU;
    boolean automatic, stressed;
    long tick;
    Job running;
    int remaining;
    String lastAccess="等待调度", lastTransfer="尚无调页";
    private int cursor,cpuTicks,diskTicks,attempts,faults,completed,cross,consecutive;
    private boolean repeatedFault;
    private int quiet;

    MemoryLab() {
        add(Pattern.LOOP,4);
        add(Pattern.LOOP,4);
    }

    int active() {
        int n=0;
        for (var job:jobs) if (!job.suspended) n++;
        return n;
    }
    int demand() {
        int n=0;
        for (var job:jobs) if (!job.suspended) n+=job.working;
        return n;
    }
    int occupied() {
        int n=0;
        for (var job:jobs) n+=job.resident;
        return n;
    }
    String status(Job job) {
        if (job.suspended) return "已挂起";
        if (job.blocked) return disk.peek()==job?"阻塞·调页":"阻塞·排队";
        if (job.retry) return "就绪·重试";
        return running==job?"运行":"就绪";
    }
    void log(String text) {
        if (events.size()>=80) events.removeLast();
        events.addFirst(tick+" 拍   "+text);
    }
    void add(Pattern pattern,int pages) {
        if (pages<2 || pages>64) throw new IllegalArgumentException("页面数应为 2–64");
        add(new Job(jobs.size()+1,pattern,pages,List.of()));
    }
    // id 为 0 表示添加进程。已有进程仅可在首次调度前更改序列。
    void manual(int id,List<Integer> addresses) {
        if (addresses.isEmpty() || addresses.size()>Sequences.LIMIT || addresses.stream().anyMatch(a->a<0 || a>65535))
            throw new IllegalArgumentException("逻辑地址序列超出范围");
        int pages=(int)addresses.stream().map(a->a>>10).distinct().count();
        if (id==0) {
            add(new Job(jobs.size()+1,Pattern.LOOP,pages,addresses));
            return;
        }
        if (tick!=0 || id<1 || id>jobs.size()) throw new IllegalArgumentException("仅可在启动前修改已有进程的地址");
        var job=new Job(id,Pattern.LOOP,pages,addresses);
        job.suspended=jobs.get(id-1).suspended;
        jobs.set(id-1,job);
        rebalance();
        log(job.name()+" 改用手工序列，循环访问 "+addresses.size()+" 条地址");
    }
    private void add(Job job) {
        if (jobs.size()>=MAX_JOBS || active()>=frames.length)
            throw new IllegalArgumentException("最多 8 个进程，每个活动进程至少需要 1 个页框");
        jobs.add(job);
        rebalance();
        log("加入 "+job.name()+"，"+job.mode()+"访问 "+job.pages+" 页");
    }
    void setPolicy(Policy value) {
        if (value!=Policy.FIFO && value!=Policy.LRU) throw new IllegalArgumentException("仅支持 FIFO 和 LRU");
        policy=value;
        restartDetection();
        log("改用 "+value);
    }
    void setScope(Scope value) {
        scope=value;
        rebalance();
        log("切换为"+scope);
    }
    void resize(int count) {
        if (count<Math.max(active(),2) || count>MAX_FRAMES)
            throw new IllegalArgumentException("页框数不得少于活动进程数，范围 2–32");
        if (count<frames.length) {
            if (scope==Scope.LOCAL) assignQuotas(count);
            while (occupied()>count) evict(victim(null));
            // 缩容时压紧剩余映射，未完成重试的页面不能被淘汰。
            var compact=new Frame[count];
            int i=0;
            for (var frame:frames) if (frame!=null) compact[i++]=frame;
            frames=compact;
        } else frames=Arrays.copyOf(frames,count);
        rebalance();
        log("物理内存调整至 "+count+" 个页框");
    }
    void control(boolean enabled) {
        automatic=enabled;
        log(enabled?"开启自动控制":"关闭自动控制");
    }
    void suspend(Job job,boolean byController) {
        if (job.suspended || active()<=1) throw new IllegalArgumentException("至少保留一个活动进程");
        job.suspended=true;
        if (running==job) running=null;
        if (disk.peek()==job) remaining=0;
        disk.remove(job);
        job.blocked=job.retry=false;
        int freed=job.resident;
        for (int i=0;i<frames.length;i++)
            if (frames[i]!=null && frames[i].owner==job) evict(i);
        rebalance();
        log((byController?"自动":"手动")+"挂起 "+job.name()+"，释放 "+freed+" 个页框");
    }
    void resume(Job job) {
        if (!job.suspended || active()>=frames.length) throw new IllegalArgumentException("请先增加物理页框");
        job.suspended=false;
        rebalance();
        log("恢复 "+job.name());
    }
    private void restartDetection() {
        consecutive=0;
        stressed=false;
        quiet=1; // 忽略跨越配置变化的采样窗口
    }
    private void rebalance() {
        assignQuotas(frames.length);
        restartDetection();
    }
    private void assignQuotas(int capacity) {
        int n=active(),extra=capacity%n;
        for (var job:jobs) {
            job.quota=job.suspended?0:capacity/n+(extra-- > 0?1:0);
            if (scope==Scope.LOCAL)
                while (job.resident>job.quota) evict(victim(job));
        }
    }

    // null 表示可以在全局范围内选择牺牲页。
    private int victim(Job limit) {
        int best=-1;
        long oldest=Long.MAX_VALUE;
        for (int i=0;i<frames.length;i++) {
            Frame f=frames[i];
            if (f==null || f.pinned() || (limit!=null && f.owner!=limit)) continue;
            long age=policy==Policy.LRU?f.used:f.loaded;
            if (age<oldest) { oldest=age; best=i; }
        }
        if (best<0) throw new IllegalStateException("没有可置换的页框");
        return best;
    }
    private void evict(int index) {
        frames[index].owner.resident--;
        frames[index]=null;
    }
    private int destination(Job job) {
        if (scope==Scope.LOCAL && job.resident>=job.quota) return victim(job);
        for (int i=0;i<frames.length;i++) if (frames[i]==null) return i;
        return victim(scope==Scope.LOCAL?job:null);
    }
    private void load(Job job) {
        int i=destination(job);
        Frame old=frames[i];
        if (old!=null) {
            if (old.owner!=job) cross++;
            evict(i);
        }
        frames[i]=new Frame(job,job.page,tick,tick);
        job.resident++;
        job.blocked=false;
        job.retry=true;
        lastTransfer="F"+i+"   "+(old==null?"空闲":old.label())+" → "+frames[i].label();
    }
    private Job dispatch() {
        for (int i=0;i<jobs.size();i++) {
            var job=jobs.get(cursor);
            cursor=(cursor+1)%jobs.size();
            if (!job.suspended && !job.blocked) return job;
        }
        return null;
    }
    private void access(Job job) {
        cpuTicks++;
        boolean retry=job.retry;
        long bit=1L<<job.page;
        boolean seen=(job.visited & bit)!=0;
        if (!retry) {
            attempts++;
            job.reference();
            job.visited|=bit;
        }
        lastAccess=job.name()+" · "+(job.addresses.isEmpty()?"":Sequences.hex(job.address())+" · ")+"页 "+job.page;
        for (int i=0;i<frames.length;i++) {
            var frame=frames[i];
            if (frame==null || frame.owner!=job || frame.page!=job.page) continue;
            frames[i]=new Frame(job,job.page,frame.loaded,tick);
            lastAccess+=(retry?" 重试成功":" 命中")+" F"+i;
            job.retry=false;
            job.completed++;
            completed++;
            job.page=job.nextPage();
            return;
        }
        if (retry) throw new IllegalStateException("待重试页面被提前换出");
        repeatedFault|=seen;
        faults++;
        job.faults++;
        job.blocked=true;
        disk.addLast(job);
        lastAccess+=" 缺页";
    }

    void step() {
        tick++;
        // CPU 与磁盘并行，当前拍新提交的缺页请求从下一拍开始服务。
        Job serving=disk.peek();
        for (var job:disk) job.blockedTicks++;
        running=dispatch();
        if (running==null) lastAccess="空闲 · 全部阻塞";
        else access(running);
        if (serving!=null) {
            diskTicks++;
            if (remaining==0) remaining=IO_TICKS;
            if (--remaining==0) load(disk.removeFirst());
        }
        if (tick%WINDOW==0) sample();
    }

    private void sample() {
        boolean high=faults>0 && faults*2>=attempts && diskTicks>=85 && cpuTicks<50 && repeatedFault;
        if (quiet>0) { quiet--; high=false; }
        consecutive=high?consecutive+1:0;
        boolean previous=stressed;
        stressed=consecutive>=3;
        if (previous!=stressed) log(stressed?"连续三个窗口异常，检测到抖动":"负载回落，解除抖动告警");
        samples.add(new Sample(tick,active(),frames.length,demand(),cpuTicks,diskTicks,attempts,
                faults,completed,cross,stressed,automatic,scope,policy));
        cpuTicks=diskTicks=attempts=faults=completed=cross=0;
        repeatedFault=false;
        if (automatic && stressed && active()>1) {
            // 同等工作集时优先挂起后加入的进程。重新采样后再决定是否需要继续干预。
            var candidate=jobs.stream().filter(j->!j.suspended)
                    .max(Comparator.comparingInt((Job j)->j.working).thenComparingInt(j->j.id)).orElseThrow();
            suspend(candidate,true);
        }
    }
}
