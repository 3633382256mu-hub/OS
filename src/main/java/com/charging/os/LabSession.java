package com.charging.os;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static com.charging.os.MemoryLab.*;
import static com.charging.os.Simulation.Policy;

/** 记录用户操作及发生时刻，固定种子和时钟让回放不依赖界面刷新速度。 */
final class LabSession {
    static final int MAX_TICKS=1_000_000;
    enum Action { ADD, ADDRESSES, SUSPEND, RESUME, FRAMES, SCOPE, POLICY, CONTROL }
    record Command(long tick,Action action,String arg,int value) {
        void apply(MemoryLab lab) {
            switch (action) {
                case ADD -> lab.add(Pattern.valueOf(arg),value);
                case ADDRESSES -> lab.manual(value,Sequences.parse(arg));
                case SUSPEND -> lab.suspend(lab.jobs.get(value-1),false);
                case RESUME -> lab.resume(lab.jobs.get(value-1));
                case FRAMES -> lab.resize(value);
                case SCOPE -> lab.setScope(Scope.valueOf(arg));
                case POLICY -> lab.setPolicy(Policy.valueOf(arg));
                case CONTROL -> lab.control(value!=0);
            }
        }
    }
    record Recording(long ticks,String commands) {}
    final MemoryLab lab=new MemoryLab();
    private final List<Command> applied=new ArrayList<>();
    private final Deque<Command> upcoming=new ArrayDeque<>();
    private long end=MAX_TICKS;
    boolean replay;

    static LabSession demo() { return scenario(false,Scope.LOCAL,Policy.LRU,true); }

    private static LabSession scenario(boolean uneven,Scope scope,Policy policy,boolean control) {
        var session=new LabSession();
        session.change(Action.SCOPE,scope.name(),0);
        session.change(Action.POLICY,policy.name(),0);
        session.replay=true;
        session.end=4500;
        for (int tick:uneven?new int[]{700,1400}:new int[]{700,1400,2200})
            session.upcoming.add(new Command(tick,Action.ADD,Pattern.LOOP.name(),uneven?2:4));
        if (control) session.upcoming.add(new Command(3000,Action.CONTROL,"",1));
        return session;
    }

    record Comparison(String load,Scope scope,Policy policy,boolean control,int active,
                      double cpu,double disk,double fault,int throughput,int cross,List<Long> byJob,Recording replay) {}

    static List<Comparison> compare() {
        var rows=new ArrayList<Comparison>();
        for (boolean uneven:new boolean[]{false,true}) for (var scope:Scope.values())
            for (var policy:List.of(Policy.LRU,Policy.FIFO)) for (boolean control:new boolean[]{false,true}) {
                if (uneven && control) continue;
                var s=scenario(uneven,scope,policy,control);
                s.advance(3000);
                var initial=s.lab.jobs.stream().mapToLong(job->job.completed).toArray();
                s.advance(1500);
                var byJob=s.lab.jobs.stream().map(job->job.completed-initial[job.id-1]).toList();
                int cpu=0,disk=0,attempts=0,faults=0,completed=0,cross=0;
                var tail=s.lab.samples.subList(30,45);
                for (var sample:tail) {
                    cpu+=sample.cpu();
                    disk+=sample.disk();
                    attempts+=sample.attempts();
                    faults+=sample.faults();
                    completed+=sample.completed();
                    cross+=sample.cross();
                }
                rows.add(new Comparison(uneven?"需求不均":"过载",scope,policy,control,s.lab.active(),
                        (double)cpu/tail.size(),(double)disk/tail.size(),100.0*faults/attempts,
                        completed,cross,byJob,s.recording()));
            }
        return rows;
    }

    static LabSession replay(Recording recording) {
        if (recording.ticks<0 || recording.ticks>MAX_TICKS) throw new IllegalArgumentException("无效的实验长度");
        var session=new LabSession();
        session.end=recording.ticks;
        session.replay=true;
        long last=0;
        for (String line:recording.commands.lines().toList()) {
            String[] parts=line.split(",");
            long tick=Long.parseLong(parts[0]);
            if (tick<last || tick>session.end) throw new IllegalArgumentException("操作时间越界");
            last=tick;
            session.upcoming.add(new Command(tick,Action.valueOf(parts[1]),parts[2],Integer.parseInt(parts[3])));
        }
        session.applyDue();
        return session;
    }
    Recording recording() {
        var text=new StringBuilder();
        for (var c:applied)
            text.append(c.tick).append(',').append(c.action).append(',').append(c.arg).append(',').append(c.value).append('\n');
        return new Recording(lab.tick,text.toString());
    }

    void change(Action action,String arg,int value) {
        if (replay) throw new IllegalStateException("回放时不能修改参数");
        apply(new Command(lab.tick,action,arg,value));
    }
    private void apply(Command command) {
        command.apply(lab);
        applied.add(command);
    }
    private void applyDue() {
        while (!upcoming.isEmpty() && upcoming.peek().tick==lab.tick) apply(upcoming.removeFirst());
    }
    boolean finished() { return lab.tick>=end; }
    void advance(int ticks) {
        for (int i=0;i<ticks && !finished();i++) {
            lab.step();
            applyDue();
        }
    }
    void takeOver() {
        replay=false;
        upcoming.clear();
        end=MAX_TICKS;
    }
    static void csv(Path path,List<Sample> samples) throws IOException {
        try (var out=Files.newBufferedWriter(path)) {
            out.write("\uFEFF窗口结束时刻(拍),活动进程,物理页框,工作集总量,置换范围,算法,CPU利用率(%),磁盘利用率(%),首次访问,缺页,缺页率(%),完成访问数,跨进程淘汰,检测到抖动,自动控制\n");
            for (var s:samples)
                out.write(s.tick()+","+s.active()+","+s.capacity()+","+s.demand()+","+s.scope()+","+s.policy()+","
                        +s.cpu()+","+s.disk()+","+s.attempts()+","+s.faults()+","+s.rate()+","+s.completed()+","
                        +s.cross()+","+s.stressed()+","+s.automatic()+"\n");
        }
    }
}
