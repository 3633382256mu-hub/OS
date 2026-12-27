package com.charging.os;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;
import static com.charging.os.Simulation.*;

record Batch(long id, List<Sample> samples) {
    static final String FIXED="当前序列";
    static final List<String> TYPES=List.of("均匀随机","局部性",FIXED);

    record Plan(Config base,String type,int length,List<Long> seeds) {
        Plan {
            seeds=List.copyOf(seeds);
            if (!TYPES.contains(type) || seeds.isEmpty() || seeds.size()>50)
                throw new IllegalArgumentException("请选择 1–50 组实验");
            if (type.equals(FIXED)) length=base.input().size();
            else if (new HashSet<>(seeds).size()!=seeds.size())
                throw new IllegalArgumentException("请使用不同的种子");
            if (length<1 || length>Sequences.LIMIT || length*seeds.size()>250_000)
                throw new IllegalArgumentException("每组 1–50000 条，每批最多 250000 条地址");
        }

        Config config(long seed) {
            var input=type.equals(FIXED)?base.input():Sequences.generate(type,length,0,0x3fff,seed,1,"1 2 3",85);
            return new Config(input,base.frames(),base.memory(),base.lookup(),base.interrupt(),base.tlb(),
                    type,seed,List.of(Policy.values()));
        }
    }

    record Sample(long experiment,long seed,Policy policy,String source,int frames,int count,boolean tlb,
                  int memory,int lookup,int interrupt,double faults,double hits,long total,double average) {}

    enum Metric {
        FAULT("缺页率 (%)",Sample::faults), HIT("TLB 命中率 (%)",Sample::hits),
        TOTAL("总耗时 (ns)",Sample::total), AVERAGE("平均耗时 (ns)",Sample::average);
        final String label;
        final ToDoubleFunction<Sample> value;
        Metric(String label,ToDoubleFunction<Sample> value) { this.label=label; this.value=value; }
        @Override public String toString() { return label; }
    }

    record Summary(Policy policy,Metric metric,int count,double mean,double min,double max) {}

    Batch {
        samples=List.copyOf(samples);
        if (samples.isEmpty()) throw new IllegalArgumentException("未找到该批实验");
    }

    List<Summary> summary() {
        var rows=new ArrayList<Summary>();
        for (Metric m:Metric.values()) {
            if (m==Metric.HIT && !samples.getFirst().tlb) continue;
            for (Policy p:Policy.values()) {
                var stats=samples.stream().filter(s->s.policy==p).mapToDouble(m.value).summaryStatistics();
                if (stats.getCount()>0) rows.add(new Summary(p,m,(int)stats.getCount(),
                        stats.getAverage(),stats.getMin(),stats.getMax()));
            }
        }
        return rows;
    }

    String conclusion() {
        var times=summary().stream().filter(s->s.metric==Metric.AVERAGE).toList();
        double best=times.stream().mapToDouble(Summary::mean).min().orElseThrow();
        String names=times.stream().filter(s->s.mean==best).map(s->s.policy.name()).collect(Collectors.joining("、"));
        return String.format(Locale.ROOT,"%s 的每次访问平均耗时最低，为 %.2f ns。%s",names,best,
                samples.getFirst().source.equals(FIXED)?"固定序列重复实验用于核对结果一致性。":"范围表示各组的最小值至最大值。");
    }

    void csv(Path path) throws IOException {
        try (var out=Files.newBufferedWriter(path)) {
            out.write("\uFEFF批次,类型,算法,指标,组数,均值,最小值,最大值,实验编号,种子,来源,页框,地址数,TLB,内存(ns),快表(ns),中断(ns),缺页率(%),命中率(%),总耗时(ns),平均耗时(ns)\n");
            for (var r:summary()) out.write(id+",汇总,"+r.policy+","+r.metric+","+r.count+","+r.mean+","
                    +r.min+","+r.max+",,,,,,,,,,,,,\n");
            for (var s:samples) out.write(id+",单组,"+s.policy+",,,,,,"+s.experiment+","+s.seed+","+s.source+","
                    +s.frames+","+s.count+","+s.tlb+","+s.memory+","+s.lookup+","+s.interrupt+","+s.faults+","
                    +(s.tlb?s.hits:"")+","+s.total+","+s.average+"\n");
        }
    }
}
