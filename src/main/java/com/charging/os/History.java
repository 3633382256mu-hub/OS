package com.charging.os;

import java.io.*;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;
import static com.charging.os.Simulation.*;
import static com.charging.os.Sequences.*;

final class History {
    record Entry(long id,String time,String source,int frames,boolean tlb,int size,String state,String summary,String selectedPolicy,long batchId) {}
    final Path file;

    History(Path file) { this.file=file; }

    private synchronized Connection open() throws Exception {
        Files.createDirectories(file.toAbsolutePath().getParent());
        var db=DriverManager.getConnection("jdbc:sqlite:"+file);
        try (Statement s=db.createStatement()) {
            s.execute("PRAGMA foreign_keys=ON");
            s.execute("PRAGMA busy_timeout=5000");
            s.execute("""
                CREATE TABLE IF NOT EXISTS experiment(
                id INTEGER PRIMARY KEY, created TEXT, source TEXT, seed INTEGER, length INTEGER,
                sequence TEXT, frames INTEGER, memory INTEGER, lookup INTEGER, interrupt INTEGER,
                tlb INTEGER, policies TEXT, state TEXT)""");
            s.execute("""
                CREATE TABLE IF NOT EXISTS result(
                exp INTEGER REFERENCES experiment(id), policy TEXT, count INTEGER, faults INTEGER,
                hits INTEGER, replacements INTEGER, total INTEGER, average REAL, fault_rate REAL,
                hit_rate REAL, PRIMARY KEY(exp,policy))""");
            s.execute("""
                CREATE TABLE IF NOT EXISTS step(
                exp INTEGER, policy TEXT, seq INTEGER, address INTEGER, page INTEGER, offset INTEGER,
                frame INTEGER, physical INTEGER, hit INTEGER, fault INTEGER, victim INTEGER,
                elapsed INTEGER, total INTEGER, snapshot TEXT, PRIMARY KEY(exp,seq,policy),
                FOREIGN KEY(exp,policy) REFERENCES result(exp,policy))""");
            // 旧库只有访问后的页框。用 NULL 区分尚未记录 TLB 的旧步骤和真实的空快表。
            var columns=new HashSet<String>();
            try (var fields=s.executeQuery("PRAGMA table_info(step)")) {
                while (fields.next()) columns.add(fields.getString("name"));
            }
            if (!columns.contains("tlb_before")) s.execute("ALTER TABLE step ADD COLUMN tlb_before INTEGER");
            if (!columns.contains("tlb_after")) s.execute("ALTER TABLE step ADD COLUMN tlb_after INTEGER");
            s.execute("""
                CREATE TABLE IF NOT EXISTS batch_member(
                exp INTEGER PRIMARY KEY REFERENCES experiment(id),
                batch INTEGER NOT NULL REFERENCES experiment(id))""");
            s.execute("""
                CREATE TABLE IF NOT EXISTS memory_lab(
                id INTEGER PRIMARY KEY, created TEXT NOT NULL, ticks INTEGER NOT NULL,
                commands TEXT NOT NULL, summary TEXT NOT NULL)""");
        } catch (Exception e) { db.close(); throw e; }
        return db;
    }

    record LabEntry(String time,LabSession.Recording recording,String summary) {
        @Override public String toString() { return time+"    "+recording.ticks()+" 拍    "+summary; }
    }

    void saveLab(LabSession.Recording recording,String summary) throws Exception {
        try (var db=open(); var p=db.prepareStatement("INSERT INTO memory_lab VALUES(NULL,?,?,?,?)")) {
            bind(p,LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")),
                    recording.ticks(),recording.commands(),summary);
            p.executeUpdate();
        }
    }

    List<LabEntry> labEntries() throws Exception {
        var entries=new ArrayList<LabEntry>();
        try (var db=open(); var s=db.createStatement();
             var r=s.executeQuery("SELECT * FROM memory_lab ORDER BY id DESC")) {
            while (r.next()) entries.add(new LabEntry(r.getString("created"),
                    new LabSession.Recording(r.getLong("ticks"),r.getString("commands")),r.getString("summary")));
        }
        return entries;
    }

    private static void bind(PreparedStatement ps,Object... values) throws SQLException {
        for (int i=0;i<values.length;i++) ps.setObject(i+1,values[i]);
    }

    void save(List<Experiment> runs) throws Exception {
        try (var db=open()) {
            db.setAutoCommit(false);
            try {
                for (Experiment run:runs) insert(db,run);
                db.commit();
            } catch (Exception e) { db.rollback(); throw e; }
        }
    }

    // 逐组计算和写入，同一批次共用事务，内存只保留一次实验的明细。
    Batch saveBatch(Batch.Plan plan) throws Exception {
        try (var db=open(); var member=db.prepareStatement("INSERT INTO batch_member VALUES(?,?)")) {
            db.setAutoCommit(false);
            long group=0;
            try {
                for (long seed:plan.seeds()) {
                    long id=insert(db,Experiment.compute(plan.config(seed)));
                    if (group==0) group=id;
                    bind(member,id,group);
                    member.executeUpdate();
                }
                var result=readBatch(db,group);
                db.commit();
                return result;
            } catch (Exception e) { db.rollback(); throw e; }
        }
    }

    Batch loadBatch(long group) throws Exception {
        try (var db=open()) { return readBatch(db,group); }
    }

    private Batch readBatch(Connection db,long group) throws SQLException {
        var samples=new ArrayList<Batch.Sample>();
        try (var p=db.prepareStatement("""
                SELECT e.*,r.* FROM batch_member b JOIN experiment e ON b.exp=e.id
                JOIN result r ON r.exp=e.id WHERE b.batch=? ORDER BY e.id,r.policy""")) {
            bind(p,group);
            try (var r=p.executeQuery()) {
                while (r.next()) samples.add(new Batch.Sample(r.getLong("id"),r.getLong("seed"),
                        Policy.valueOf(r.getString("policy")),r.getString("source"),r.getInt("frames"),
                        r.getInt("count"),r.getBoolean("tlb"),r.getInt("memory"),r.getInt("lookup"),
                        r.getInt("interrupt"),r.getDouble("fault_rate"),r.getDouble("hit_rate"),
                        r.getLong("total"),r.getDouble("average")));
            }
        }
        return new Batch(group,samples);
    }

    private long insert(Connection db,Experiment run) throws SQLException {
        var c=run.config();
        var time=LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        try (var main=db.prepareStatement("INSERT INTO experiment VALUES(NULL,?,?,?,?,?,?,?,?,?,?,?,?)");
             var result=db.prepareStatement("INSERT INTO result VALUES(?,?,?,?,?,?,?,?,?,?)");
             var detail=db.prepareStatement("INSERT INTO step VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            bind(main,time,c.source(),c.seed(),c.input().size(),format(c.input()),c.frames(),c.memory(),
                    c.lookup(),c.interrupt(),c.tlb(),c.policies().stream().map(Enum::name).collect(Collectors.joining(",")),run.state());
            main.executeUpdate();
            long id;
            try (var s=db.createStatement(); var keys=s.executeQuery("SELECT last_insert_rowid()")) {
                keys.next();
                id=keys.getLong(1);
            }
            for (var item:run.stats().entrySet()) {
                Stats t=item.getValue();
                bind(result,id,item.getKey().name(),t.count,t.faults,t.hits,t.replacements,t.total,t.average(),
                        t.rate(t.faults),c.tlb()?t.rate(t.hits):null);
                result.executeUpdate();
            }
            int pending=0;
            for (Step a:run.steps()) {
                bind(detail,id,a.policy().name(),a.number(),a.address(),a.page(),a.offset(),a.frame(),a.physical(),
                        a.hit(),a.fault(),a.victim(),a.elapsed(),a.total(),a.snapshot(),a.before().cached(),a.after().cached());
                detail.addBatch();
                if (++pending==500) { detail.executeBatch(); pending=0; }
            }
            if (pending>0) detail.executeBatch();
            return id;
        }
    }

    List<Entry> query(String date,String policy,int frames,int mode) throws Exception {
        var rows=new ArrayList<Entry>();
        String sql="""
                SELECT e.*, b.batch, group_concat(r.policy||' '||r.faults||'/'||r.count,'    ') AS summary
                FROM experiment e JOIN result r ON r.exp=e.id
                LEFT JOIN batch_member b ON b.exp=e.id
                WHERE e.created LIKE ? AND (?='' OR r.policy=?) AND (?=0 OR e.frames=?)
                AND (?=-1 OR e.tlb=?) GROUP BY e.id ORDER BY e.id DESC""";
        try (var db=open();var p=db.prepareStatement(sql)) {
            bind(p,date+"%",policy,policy,frames,frames,mode,mode);
            try (var r=p.executeQuery()) {
                while (r.next()) rows.add(new Entry(r.getLong("id"),r.getString("created"),r.getString("source"),
                        r.getInt("frames"),r.getBoolean("tlb"),r.getInt("length"),r.getString("state"),r.getString("summary"),policy,r.getLong("batch")));
            }
        }
        return rows;
    }

    Experiment load(long id) throws Exception { return load(id,""); }

    Experiment load(long id,String policy) throws Exception {
        try (var db=open();var main=db.prepareStatement("SELECT * FROM experiment WHERE id=?");
             var detail=db.prepareStatement("SELECT * FROM step WHERE exp=? AND (?='' OR policy=?) ORDER BY seq,rowid")) {
            bind(main,id);
            bind(detail,id,policy,policy);
            try (var r=main.executeQuery();var d=detail.executeQuery()) {
                if (!r.next()) throw new SQLException("找不到实验记录");
                var c=new Config(parse(r.getString("sequence")),r.getInt("frames"),r.getInt("memory"),
                        r.getInt("lookup"),r.getInt("interrupt"),r.getBoolean("tlb"),r.getString("source"),
                        r.getLong("seed"),Arrays.stream(r.getString("policies").split(","))
                            .filter(p->policy.isEmpty() || p.equals(policy)).map(Policy::valueOf).toList());
                var steps=new ArrayList<Step>();
                var last=new EnumMap<Policy,State>(Policy.class);
                State empty=State.empty(c.frames());
                while (d.next()) {
                    var p=Policy.valueOf(d.getString("policy"));
                    var prev=last.getOrDefault(p,empty);
                    int address=d.getInt("address"), victim=d.getInt("victim");
                    long bits=d.getLong("tlb_before");
                    if (d.wasNull()) bits=prev.cached();
                    var before=new State(prev.frames(),bits);
                    long updated=d.getLong("tlb_after");
                    if (d.wasNull() && c.tlb()) {
                        // 旧版本在每次缺页时立即回填，淘汰时同步失效。
                        updated=bits | (1L << (address>>10));
                        if (victim>=0) updated &= ~(1L<<victim);
                    }
                    var after=new State(d.getString("snapshot"),updated);
                    last.put(p,after);
                    steps.add(new Step(p,d.getInt("seq"),address,d.getInt("frame"),d.getBoolean("hit"),
                            d.getBoolean("fault"),victim,d.getLong("elapsed"),d.getLong("total"),before,after));
                }
                return new Experiment(c,steps,r.getString("state"));
            }
        }
    }

    static void csv(Path path,Experiment run) throws IOException {
        try (var w=Files.newBufferedWriter(path)) {
            w.write("\uFEFF序号,算法,逻辑地址,页号,偏移,页框,物理地址,TLB,缺页,淘汰页,耗时(ns),累计(ns),页框快照,页框数,内存(ns),快表(ns),中断(ns),种子\n");
            var c=run.config();
            for (Step s:run.steps()) w.write(s.number()+","+s.policy()+","+hex(s.address())+","+s.page()+","+
                    s.offset()+","+s.frame()+","+hex(s.physical())+","+s.status(c.tlb())+","+(s.fault()?"是":"否")+","+
                    (s.victim()<0?"":s.victim())+","+s.elapsed()+","+s.total()+","+s.snapshot()+","+c.frames()+","+
                    c.memory()+","+c.lookup()+","+c.interrupt()+","+c.seed()+"\n");
        }
    }
}
