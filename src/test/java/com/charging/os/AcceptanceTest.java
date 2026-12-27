package com.charging.os;

import java.nio.file.*;
import java.sql.DriverManager;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static com.charging.os.Simulation.*;
import static com.charging.os.Sequences.*;

class AcceptanceTest {
    @TempDir Path dir;

    private Config config(List<Integer> input,int frames,boolean tlb) {
        return new Config(input,frames,100,10,2000,tlb,"示例",42,List.of(Policy.values()));
    }

    @Test void snapshotsIncludeIndependentTlbAndReplacement() throws Exception {
        var c=new Config(List.of(65535,65535,0,0),1,100,10,2000,true,"测试",0,List.of(Policy.FIFO));
        var engine=new Simulation(c,Policy.FIFO);
        var first=engine.advance();
        engine.clearTlb();
        var fill=engine.advance();
        var replace=engine.advance();
        var hit=engine.advance();
        var run=new Experiment(c,List.of(first,fill,replace,hit),"已完成");
        var db=new History(dir.resolve("历史.db"));
        db.save(List.of(run));
        var restored=db.load(1);
        assertEquals(run,restored);
        assertEquals(Long.MIN_VALUE,first.after().cached());
        assertEquals(0,fill.before().frame(63));
        assertEquals(-1,fill.before().tlbFrame(63));
        assertEquals(0,fill.after().tlbFrame(63));
        assertEquals(Phase.FILL,fill.stages(c).get(3).phase());
        var change=replace.stages(c).stream().filter(s->s.phase()==Phase.UPDATE).findFirst().orElseThrow();
        assertEquals(0,change.before().tlbFrame(63));
        assertEquals(-1,change.after().tlbFrame(63));
        assertEquals(0,change.after().tlbFrame(0));
        assertEquals(List.of(Phase.SPLIT,Phase.TLB,Phase.ACCESS),hit.phases(true));
        for (var experiment:List.of(restored,Experiment.compute(config(parse(SAMPLE),3,false)))) {
            for (var step:experiment.steps()) {
                var state=step.before();
                var stages=step.stages(experiment.config());
                for (var stage:stages) {
                    assertEquals(state,stage.before());
                    state=stage.after();
                    if (!experiment.config().tlb()) assertEquals(0,state.cached());
                }
                assertEquals(step.after(),state);
                assertEquals(step.elapsed(),stages.getLast().elapsed());
            }
        }
    }

    @Test void oldSchemaAndFilteredHistory() throws Exception {
        var c=config(parse(SAMPLE),3,true);
        var run=Experiment.compute(c);
        var db=new History(dir.resolve("旧版 数据库.db"));
        db.save(List.of(run,Experiment.compute(c.anomaly(3))));
        try (var conn=DriverManager.getConnection("jdbc:sqlite:"+db.file);var s=conn.createStatement()) {
            s.execute("ALTER TABLE step DROP COLUMN tlb_after");
            s.execute("ALTER TABLE step DROP COLUMN tlb_before");
        }
        assertEquals(run,db.load(1));
        var rows=db.query("","LRU",0,-1);
        assertEquals(1,rows.size());
        assertEquals("LRU 5/8",rows.getFirst().summary());
        var filtered=db.load(1,rows.getFirst().selectedPolicy());
        assertEquals(List.of(Policy.LRU),filtered.config().policies());
        assertEquals(8,filtered.steps().size());
        assertEquals(filtered,Experiment.compute(filtered.config()));
        assertEquals(2,db.query("","FIFO",0,1).size());
    }

    @Test void multipleSeedsAndCsv() throws Exception {
        var db=new History(dir.resolve("batch.db"));
        var base=config(parse(SAMPLE),3,true);
        for (var type:List.of("均匀随机","局部性")) {
            var batch=db.saveBatch(new Batch.Plan(base,type,1000,List.of(1L,2L,3L,4L,5L)));
            assertEquals(15,batch.samples().size());
            assertEquals(batch,db.loadBatch(batch.id()));
            assertEquals(12,batch.summary().size());
            for (var r:batch.summary()) {
                assertEquals(5,r.count());
                assertTrue(r.min()<=r.mean()+1e-8 && r.mean()<=r.max()+1e-8);
                System.out.printf(Locale.ROOT,"BATCH,%s,%s,%s,%.4f,%.4f,%.4f%n",type,r.metric(),r.policy(),r.mean(),r.min(),r.max());
            }
            var sample=batch.samples().getFirst();
            var stats=db.load(sample.experiment()).stats().get(sample.policy());
            assertEquals(stats.rate(stats.faults),sample.faults());
            assertEquals(stats.total,sample.total());
            assertEquals(batch.id(),db.query("","OPT",3,1).getFirst().batchId());
            var csv=dir.resolve("汇总.csv");
            batch.csv(csv);
            var lines=Files.readAllLines(csv);
            assertEquals(28,lines.size());
            for (String line:lines) assertEquals(21,line.split(",",-1).length);
        }
        assertThrows(IllegalArgumentException.class,()->new Batch.Plan(base,"均匀随机",10,List.of(1L,1L)));
        var fixed=db.saveBatch(new Batch.Plan(config(parse(SAMPLE),3,false),Batch.FIXED,8,List.of(1L,1L)));
        assertEquals(9,fixed.summary().size());
        assertTrue(fixed.summary().stream().allMatch(s->s.min()==s.max()));
    }

    @Test @Timeout(60) void thirtyThousandAddresses() throws Exception {
        var c=config(generate("均匀随机",30000,0,65535,42,1,"",0),3,true);
        var run=Experiment.compute(c);
        assertEquals(90000,run.steps().size());
        var db=new History(dir.resolve("30k.db"));
        db.save(List.of(run));
        assertEquals(run,db.load(1));
        for (var p:Policy.values()) assertEquals(30000,run.stats().get(p).count);
    }
}
