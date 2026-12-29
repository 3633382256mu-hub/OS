package com.charging.os;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static com.charging.os.Simulation.*;
import static com.charging.os.Sequences.*;

class SimulationTest {
    private Config config(List<Integer> input,int frames,boolean tlb) {
        return new Config(input,frames,100,10,2000,tlb,"测试",42,List.of(Policy.values()));
    }

    @Test void manualAddresses() {
        var data=parse("0，1023; 1024\n65535、1024",Radix.DECIMAL);
        assertEquals(List.of(0,1023,1024,65535,1024),data);
        assertEquals(data,parse(format(data)));
        assertEquals(0x1024,parse("1024").getFirst());
        for (String bad:List.of("",", ;","0x10","123H","65536","-1","3.5","99999999999"))
            assertThrows(IllegalArgumentException.class,()->parse(bad,Radix.DECIMAL));
        assertTrue(assertThrows(IllegalArgumentException.class,()->parse("1\n2，3；ZZ")).getMessage().contains("第 2 行第 3 项"));
        assertThrows(IllegalArgumentException.class,()->parse("0 ".repeat(LIMIT+1),Radix.DECIMAL));
    }

    @Test void bounds() {
        assertEquals(List.of(0,1023,1024,65535),parse("0x0,03ffH、0400\nffffh"));
        for (var bad:List.of("","0x","12345H","-1","GG","0000\n53245H"))
            assertThrows(IllegalArgumentException.class,()->parse(bad));
        assertTrue(assertThrows(IllegalArgumentException.class,()->parse("0\nxx")).getMessage().contains("第 2 行"));
        var step=new Simulation(config(List.of(65535),64,true),Policy.FIFO).advance();
        assertEquals(63,step.page());
        assertEquals(1023,step.physical());
    }

    @Test void timingAndInvalidation() {
        for (var p:Policy.values()) {
            var data=List.of(0,1,2,1024,0);
            var a=new Simulation(config(data,1,true),p);
            assertEquals(2220,a.advance().elapsed());
            assertEquals(110,a.advance().elapsed());
            a.clearTlb();
            assertEquals(210,a.advance().elapsed());
            assertEquals(0,a.advance().victim());
            assertTrue(a.advance().fault());
            var b=new Simulation(config(data,1,false),p);
            assertEquals(2300,b.advance().elapsed());
            assertEquals(200,b.advance().elapsed());
        }
    }

    @Test void belady() {
        int[] expected={12,12,9,10,5,5};
        for (int i=1;i<=6;i++) {
            var run=Experiment.compute(config(BELADY,i,true).anomaly(i));
            assertEquals(expected[i-1],run.stats().get(Policy.FIFO).faults);
        }
    }

    @Test void policies() {
        var c=config(List.of(1024,2048,3072,1024,4096,2048,1024),3,true);
        var steps=Experiment.compute(c).steps();
        assertEquals(List.of(1,2,3),steps.subList(12,15).stream().map(Step::victim).toList());
        var all=Experiment.compute(config(BELADY,3,true)).stats();
        assertEquals(10,all.get(Policy.LRU).faults);
        assertEquals(7,all.get(Policy.OPT).faults);
    }

    @Test void generators() {
        for (var type:TYPES) {
            var data=generate(type,1000,888,4096,17,2,"0 1 3",100);
            assertEquals(data,generate(type,1000,888,4096,17,2,"0 1 3",100));
            assertTrue(data.stream().allMatch(x -> x>=888 && x<=4096));
            if (type.equals("局部性")) assertTrue(data.stream().allMatch(x -> Set.of(0,1,3).contains(x>>10)));
            if (type.equals("循环")) assertEquals(List.of(0,1,3,0),data.stream().limit(4).map(x->x>>10).toList());
            if (type.equals("顺序")) assertEquals(List.of(0,2,4,1),data.stream().limit(4).map(x->x>>10).toList());
        }
    }

    @Test @Timeout(40) void concurrentBatchesAndHistory(@TempDir Path dir) throws Exception {
        var c=config(generate("均匀随机",10000,0,65535,42,1,"",0),3,true);
        var run=Experiment.compute(c);
        try (var workers=new ParallelRun(c)) {
            assertEquals(run.steps().subList(0,3),workers.request(1).join());
            assertEquals(run.steps().subList(3,30000),workers.request(9999).join());
        }
        for (int i=0;i<30000;i++) assertEquals(i/3+1,run.steps().get(i).number());
        var history=new History(dir.resolve("中文 记录.db"));
        history.save(List.of(run,Experiment.compute(c.anomaly(4))));
        assertEquals(2,history.query("","",0,-1).size());
        var rows=history.query("","LRU",3,1);
        assertEquals(1,rows.size());
        assertEquals(run,history.load(rows.getFirst().id()));
        var path=dir.resolve("results.csv");
        History.csv(path,run);
        try (var lines=Files.lines(path)) { assertEquals(30001,lines.count()); }
    }

    @Test void measurements() {
        for (String type:List.of("指导书","均匀随机","局部性","顺序","循环")) {
            for (int seed=1; seed<=(type.equals("指导书")?1:3);seed++) {
                var data=type.equals("指导书")?parse(SAMPLE):generate(type,1000,0,16383,seed,1,"1 2 3",85);
                for (int frames:new int[]{3,4}) for (boolean tlb:new boolean[]{true,false}) {
                    var run=Experiment.compute(config(data,frames,tlb));
                    for (var entry:run.stats().entrySet()) {
                        var t=entry.getValue();
                        System.out.printf(Locale.ROOT,"DATA,%s,%d,%d,%b,%s,%d,%d,%.2f%n",
                                type,seed,frames,tlb,entry.getKey(),t.faults,t.total,t.average());
                    }
                }
            }
        }
    }
}
