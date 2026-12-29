package com.charging.os;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.charging.os.MemoryLab.*;
import static com.charging.os.LabSession.Action.*;
import static com.charging.os.Simulation.Policy;

class MemoryLabTest {
    @Test void manualSequenceFollowsCompletedRequestsAndReplays(@TempDir Path path) throws Exception {
        var s=new LabSession();
        s.change(ADDRESSES,"FFFFH FC00H 0000H",1);
        var job=s.lab.jobs.getFirst();
        assertEquals(2,job.pages);
        s.advance(21);
        assertTrue(job.retry);
        assertEquals(65535,job.address());
        assertEquals(63,job.page);
        s.advance(1);
        assertEquals(0xFC00,job.address());
        s.advance(1);
        assertEquals(0,job.address());
        assertEquals(1,job.faults);
        assertThrows(IllegalArgumentException.class,()->s.change(ADDRESSES,"0000H",1));
        s.change(ADDRESSES,"0401H",0);
        s.advance(777);
        assertTrue(job.completed>3);
        assertEquals(job.addresses.get((int)(job.completed%3)),job.address());
        assertEquals(1,s.lab.jobs.getLast().pages);
        var db=new History(path.resolve("manual.db"));
        db.saveLab(s.recording(),"手工地址");
        var replay=LabSession.replay(db.labEntries().getFirst().recording());
        replay.advance(800);
        assertEquals(s.lab.samples,replay.lab.samples);
        assertEquals(s.recording(),replay.recording());
        assertEquals(job.address(),replay.lab.jobs.getFirst().address());
    }

    @Test void diskIsSerialAndRetryIsNotAnotherReference() {
        var m=new MemoryLab();
        var a=m.jobs.getFirst();
        var b=m.jobs.getLast();
        m.step();
        assertTrue(a.blocked);
        m.step();
        assertEquals(List.of(a,b),List.copyOf(m.disk));
        assertEquals(19,m.remaining);
        for (int i=0;i<19;i++) m.step();
        assertTrue(a.retry);
        assertEquals(20,a.blockedTicks);
        assertEquals(0,b.resident);
        m.step();
        assertEquals(1,a.completed);
        assertEquals(1,a.attempts);
        assertEquals(1,a.faults);
        for (int i=0;i<19;i++) m.step();
        assertTrue(b.retry);
        assertEquals(39,b.blockedTicks);
        assertNotSame(m.frames[0].owner(),m.frames[1].owner());
        assertEquals(0,m.frames[1].page());
    }

    @Test void globalCanEvictForeignPagesAndLocalCannot() {
        for (var policy:List.of(Policy.LRU,Policy.FIFO)) for (var scope:Scope.values()) {
            var s=new LabSession();
            s.change(FRAMES,"",5);
            s.change(POLICY,policy.name(),0);
            s.change(SCOPE,scope.name(),0);
            s.change(ADD,"LOOP",4);
            s.advance(1600);
            int stolen=s.lab.samples.stream().mapToInt(Sample::cross).sum();
            assertEquals(scope==Scope.GLOBAL,stolen>0);
            if (scope==Scope.LOCAL) {
                assertEquals(List.of(2,2,1),s.lab.jobs.stream().map(j->j.resident).toList());
            }
        }
    }

    @Test void demoMeasuresPressureAndRecovery() {
        var s=LabSession.demo();
        s.advance(5000);
        assertEquals(4500,s.lab.tick);
        var samples=s.lab.samples;
        for (var a:samples)
            System.out.printf(Locale.ROOT,"LAB %d active=%d demand=%d CPU=%d IO=%d faults=%.1f completed=%d alert=%b%n",
                    a.tick(),a.active(),a.demand(),a.cpu(),a.disk(),a.rate(),a.completed(),a.stressed());
        assertTrue(samples.subList(0,14).stream().noneMatch(Sample::stressed));
        assertTrue(samples.subList(25,30).stream().allMatch(a->a.stressed() && a.completed()<15));
        assertEquals(3,s.lab.active());
        assertTrue(samples.subList(40,45).stream().allMatch(a->!a.stressed() && a.completed()==100));
        assertEquals(2,s.lab.events.stream().filter(t->t.contains("自动挂起")).count());
    }

    @Test void comparisonsAreReproducibleAndCaptureTradeOffs() {
        var results=LabSession.compare();
        assertEquals(12,results.size());
        for (var r:results) {
            var replay=LabSession.replay(r.replay());
            replay.advance(4500);
            assertEquals(r.throughput(),replay.lab.samples.stream().filter(a->a.tick()>3000)
                    .mapToInt(Sample::completed).sum());
            assertEquals(r.throughput(),r.byJob().stream().mapToLong(Long::longValue).sum());
            System.out.printf(Locale.ROOT,"COMPARE %s %s %s control=%b active=%d completed=%d cpu=%.1f io=%.1f faults=%.2f cross=%d jobs=%s%n",
                    r.load(),r.scope(),r.policy(),r.control(),r.active(),r.throughput(),r.cpu(),r.disk(),r.fault(),r.cross(),r.byJob());
        }
        assertTrue(results.get(1).throughput()>results.get(0).throughput());
        assertTrue(results.get(1).active()<results.get(0).active());
        assertTrue(results.get(10).throughput()>results.get(8).throughput());
    }

    @Test void aColdStartAloneDoesNotTriggerSuspension() {
        var m=new MemoryLab();
        m.resize(32);
        m.add(Pattern.LOOP,24);
        m.setScope(Scope.GLOBAL);
        m.control(true);
        for (int i=0;i<2000;i++) m.step();
        assertTrue(m.samples.stream().noneMatch(Sample::stressed));
        assertEquals(3,m.active());
    }

    @Test void recordingAndExport(@TempDir Path path) throws Exception {
        var s=new LabSession();
        s.change(ADD,"HOT",6);
        s.change(ADD,"RANDOM",8);
        s.advance(321);
        s.change(SUSPEND,"",1);
        s.change(FRAMES,"",7);
        s.change(SCOPE,"GLOBAL",0);
        s.advance(79);
        s.change(RESUME,"",1);
        s.advance(700);
        var db=new History(path.resolve("lab.db"));
        db.saveLab(s.recording(),"多进程实验");
        var replay=LabSession.replay(db.labEntries().getFirst().recording());
        for (int i=0;i<120;i++) replay.advance(11);
        assertEquals(s.recording(),replay.recording());
        assertEquals(s.lab.samples,replay.lab.samples);
        assertEquals(new ArrayList<>(s.lab.events),new ArrayList<>(replay.lab.events));
        var csv=path.resolve("实验.csv");
        LabSession.csv(csv,s.lab.samples);
        var lines=Files.readAllLines(csv);
        assertEquals(12,lines.size());
        assertTrue(lines.stream().allMatch(line->line.split(",").length==15));
    }

    @Test void interactiveChangesPreserveFrameAndQueueInvariants() {
        var random=new Random(27);
        var m=new MemoryLab();
        for (var p:Pattern.values()) m.add(p,7);
        for (int i=1;i<=12000;i++) {
            if (i%23==0) {
                var job=m.jobs.get(random.nextInt(m.jobs.size()));
                if (job.suspended && m.active()<m.frames.length) m.resume(job);
                else if (!job.suspended && m.active()>1) m.suspend(job,false);
            }
            if (i%39==0) m.resize(random.nextInt(Math.max(2,m.active()),MAX_FRAMES+1));
            if (i%57==0) m.setScope(random.nextBoolean()?Scope.GLOBAL:Scope.LOCAL);
            m.step();
            Set<String> mappings=new HashSet<>();
            for (var f:m.frames) if (f!=null) {
                assertFalse(f.owner().suspended);
                assertTrue(mappings.add(f.label()));
            }
            assertEquals(m.occupied(),mappings.size());
            for (var j:m.jobs) {
                assertEquals(m.disk.contains(j),j.blocked);
                if (m.scope==Scope.LOCAL) assertTrue(j.resident<=j.quota);
                if (j.retry) assertTrue(mappings.contains(j.name()+" · "+j.page));
            }
        }
    }
}
