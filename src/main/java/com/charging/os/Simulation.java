package com.charging.os;

import java.util.*;

final class Simulation {
    enum Policy {
        FIFO("先进先出"), LRU("最近最少使用"), OPT("最佳置换");
        final String label;
        Policy(String label) { this.label = label; }
    }

    record Config(List<Integer> input, int frames, int memory, int lookup, int interrupt,
                  boolean tlb, String source, long seed, List<Policy> policies) {
        Config {
            input = List.copyOf(input);
            policies = List.copyOf(policies);
            if (input.isEmpty() || input.size() > Sequences.LIMIT || input.stream().anyMatch(a -> a<0 || a>65535))
                throw new IllegalArgumentException("访问序列超出范围");
            if (frames<1 || frames>64 || memory<1 || lookup<0 || interrupt<0 || policies.isEmpty()
                    || new HashSet<>(policies).size()!=policies.size()) throw new IllegalArgumentException("实验参数无效");
        }
        Config anomaly(int n) {
            return new Config(Sequences.BELADY,n,memory,lookup,interrupt,tlb,"Belady",0,List.of(Policy.FIFO));
        }
    }

    enum Phase {
        SPLIT("地址拆分"), TLB("查询快表"), TABLE("查询页表"), FILL("回填快表"),
        FAULT("缺页中断"), CHOOSE("选择页框"), UPDATE("更新映射"),
        RETRY("重新执行"), ACCESS("物理访存");
        final String label;
        Phase(String label) { this.label = label; }
    }

    // 页表与页框一一对应，TLB 有效位单独保存（包括第 63 页）。
    record State(String frames, long cached) {
        static State empty(int count) {
            return new State(String.join(" ", Collections.nCopies(count,"–")),0);
        }
        int frame(int page) {
            return Arrays.asList(frames.split(" ")).indexOf(Integer.toString(page));
        }
        int tlbFrame(int page) {
            return (cached & (1L << page)) == 0 ? -1 : frame(page);
        }
    }

    record Stage(Phase phase, State before, State after, long elapsed) {}

    record Step(Policy policy, int number, int address, int frame, boolean hit, boolean fault,
                int victim, long elapsed, long total, State before, State after) {
        String snapshot() { return after.frames; }

        // 每条路径最多写一次映射。只读阶段共享不可变快照，避免为每步复制多张 64 项表。
        List<Stage> stages(Config c) {
            var result = new ArrayList<Stage>();
            State state = before;
            long spent = 0;
            for (Phase phase : phases(c.tlb)) {
                spent += switch (phase) {
                    case TLB -> c.lookup;
                    case TABLE, ACCESS -> c.memory;
                    case FAULT -> c.interrupt;
                    case RETRY -> c.tlb ? c.lookup : c.memory;
                    default -> 0;
                };
                State next = phase==Phase.FILL || phase==Phase.UPDATE ? after : state;
                result.add(new Stage(phase,state,next,spent));
                state = next;
            }
            return result;
        }

        int page() { return address >> 10; }
        int offset() { return address & 1023; }
        int physical() { return (frame << 10) | offset(); }
        String mapping() { return "P" + page() + " → F" + frame; }
        String status(boolean tlb) { return !tlb ? "关闭" : hit ? "命中" : "未命中"; }
        List<Phase> phases(boolean tlb) {
            var phases = new ArrayList<>(List.of(Phase.SPLIT));
            if (tlb) phases.add(Phase.TLB);
            if (!hit) phases.add(Phase.TABLE);
            if (fault) phases.addAll(List.of(Phase.FAULT,Phase.CHOOSE,Phase.UPDATE,Phase.RETRY));
            else if (!hit && tlb) phases.add(Phase.FILL);
            phases.add(Phase.ACCESS);
            return phases;
        }
        String explain(Phase phase, Config c) {
            return switch (phase) {
                case SPLIT -> Sequences.hex(address)+" → 页号 "+page()+"，偏移 "+offset();
                case TLB -> "P"+page()+" "+status(true)+"  +"+c.lookup+" ns";
                case TABLE -> (fault ? "页表项无效" : mapping())+"  +"+c.memory+" ns";
                case FILL -> "写入 TLB   "+mapping();
                case FAULT -> "调入 P"+page()+"，含映射更新  +"+c.interrupt+" ns";
                case CHOOSE -> victim<0 ? "使用空闲页框 F"+frame : policy+" 淘汰 P"+victim+"，释放 F"+frame;
                case UPDATE -> (victim<0 ? "" : "撤销 P"+victim+"，")+"写入页表"+(c.tlb?"与快表  ":"  ")+mapping();
                case RETRY -> (c.tlb?"重查快表  +"+c.lookup:"重查页表  +"+c.memory)+" ns";
                case ACCESS -> "F"+frame+" × 1024 + "+offset()+" = "+Sequences.hex(physical())+"  +"+c.memory+" ns";
            };
        }
    }

    static final class Stats {
        int count, hits, faults, replacements;
        long total;
        void add(Step s) {
            count++;
            if (s.hit) hits++;
            if (s.fault) faults++;
            if (s.victim>=0) replacements++;
            total += s.elapsed;
        }
        double average() { return count==0 ? 0 : (double)total/count; }
        double rate(int value) { return count==0 ? 0 : 100.0*value/count; }
    }

    // 每个算法独占一份映射。next[i] 表示同一页在第 i 项之后的首次访问位置。
    private final Config c;
    private final Policy policy;
    private final int[] table = new int[64], cache = new int[64], frames, priority, next;
    private int index;
    private long total;
    private State state;

    Simulation(Config c, Policy policy) {
        this.c = c;
        this.policy = policy;
        state = State.empty(c.frames);
        frames = new int[c.frames];
        priority = new int[c.frames];
        Arrays.fill(frames,-1);
        Arrays.fill(table,-1);
        Arrays.fill(cache,-1);
        next = new int[c.input.size()];
        if (policy == Policy.OPT) {
            int[] after = new int[64];
            Arrays.fill(after,Integer.MAX_VALUE);
            for (int i=next.length-1;i>=0;i--) {
                int p = c.input.get(i)>>10;
                next[i] = after[p];
                after[p] = i;
            }
        }
    }

    private int choose() {
        int best=0;
        for (int i=0;i<frames.length;i++) {
            if (frames[i]<0) return i;
            int order = Integer.compare(priority[i],priority[best]);
            if ((policy==Policy.OPT ? order>0 : order<0) || (order==0 && frames[i]<frames[best])) best=i;
        }
        return best;
    }

    void clearTlb() {
        Arrays.fill(cache,-1);
        state = new State(state.frames,0);
    }

    Step advance() {
        int address = c.input.get(index), p = address>>10;
        boolean hit = c.tlb && cache[p]>=0;
        int f = hit ? cache[p] : table[p], victim=-1;
        boolean fault = f<0;
        long elapsed = c.tlb ? c.lookup : 0;
        if (!hit) elapsed += c.memory;
        if (fault) {
            f = choose();
            victim = frames[f];
            if (victim>=0) table[victim] = cache[victim] = -1;
            frames[f] = p;
            table[p] = f;
            // 中断已包含页表和快表更新，返回后只重查一次快表或页表。
            elapsed += (long)c.interrupt + (c.tlb ? c.lookup : c.memory);
        }
        if (c.tlb && !hit) cache[p] = f;
        if (fault || policy!=Policy.FIFO) priority[f] = policy==Policy.OPT ? next[index] : index;
        elapsed += c.memory;
        total += elapsed;
        State before = state;
        if (fault || c.tlb && !hit) {
            long bits = before.cached;
            if (victim>=0) bits &= ~(1L<<victim);
            if (c.tlb) bits |= 1L<<p;
            String snapshot = before.frames;
            if (fault) {
                StringJoiner pages = new StringJoiner(" ");
                for (int page : frames) pages.add(page<0 ? "–" : Integer.toString(page));
                snapshot = pages.toString();
            }
            state = new State(snapshot,bits);
        }
        return new Step(policy,++index,address,f,hit,fault,victim,elapsed,total,before,state);
    }
}
