package com.charging.os;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.util.Duration;
import static com.charging.os.Simulation.*;
import static com.charging.os.Sequences.*;
import static com.charging.os.Views.*;

public class HelloController {
    @FXML private HBox nav;
    @FXML private StackPane pages;
    @FXML private Label notice;

    private final Inputs inputs=new Inputs(this::message);
    private final Button start=primary("开始",this::toggle), step=button("地址单步",()->manual(false)),
            micro=button("阶段微步",()->manual(true)), stop=button("停止",()->finish("已停止")),
            export=button("导出 CSV",this::exportCsv), anomaly=primary("运行 1–6 页框",this::belady);
    private final ComboBox<Policy> focus=combo(List.of(Policy.values()));
    private final ComboBox<String> speed=combo(List.of("0.5×","1×","2×","4×","8×"));
    private final CheckBox fast=new CheckBox("跳过动画");
    private final Label progress=muted("就绪"), address=label("0E8AH","mono"), explain=new Label(),
            pageInfo=muted(""), count=muted("0 条");
    private final HBox lanes=row(), phases=row();
    private final Label cacheLabel=label("TLB  —","phase"), tableLabel=label("页表  —","phase");
    private final BatchView batch=new BatchView(this::runBatch,this::exportBatch);
    private Inspector inspector;
    private final Map<Policy,Lane> cards=new EnumMap<>(Policy.class);
    private final TableView<Step> trace=table("点击“地址单步”查看第一次访问，或点击“开始”连续运行");
    private final TableView<History.Entry> records=table("没有符合条件的实验");
    private final DatePicker date=new DatePicker();
    private final ComboBox<String> alg=combo(List.of("全部算法","FIFO","LRU","OPT")),
            mode=combo(List.of("全部模式","关闭 TLB","开启 TLB"));
    private final TextField filter=new TextField();
    private final Reports reports=new Reports(anomaly);
    private final History history=new History(Path.of(System.getProperty("pager.home",
            Path.of(System.getProperty("user.home"),".os-paging").toString()),"os-data.db"));
    private final ExecutorService io=Executors.newSingleThreadExecutor(Thread.ofPlatform().name("paging-storage").factory());
    private final LabView lab=new LabView(history,io,this::message);
    private final Timeline timeline=new Timeline(new KeyFrame(Duration.millis(400),e->tick()));
    private final List<Step> data=new ArrayList<>();
    private final Button prev=button("上一页",()->paginate(this.page-1)), next=button("下一页",()->paginate(this.page+1));
    private static final int PAGE_SIZE=120;
    private Config config;
    private ParallelRun workers;
    private List<Step> playback, pending;
    private int completed, phase, page, generation, selected;
    private boolean active, playing, waiting, boundary, busy, single;
    private String status="就绪";

    @FXML private void initialize() {
        for (Policy p:Policy.values()) {
            var lane=new Lane(p);
            cards.put(p,lane);
            lanes.getChildren().add(lane.box);
        }
        for (Phase p:Phase.values()) phases.getChildren().add(label(p.label,"phase"));
        phases.setSpacing(4);
        speed.setValue("1×");
        speed.setOnAction(e->timeline.setRate(Double.parseDouble(speed.getValue().replace("×",""))));
        timeline.setCycleCount(Animation.INDEFINITE);
        fast.setOnAction(e->{ if (fast.isSelected() && playing) tick(); });
        traceColumns();
        var toolbar=row(start,step,micro,stop,button("重置",this::reset),gap(),fast,speed);
        focus.setOnAction(e->showFocus());
        var process=card(row(title("地址变换"),focus,address,pageInfo,gap(),button("页表与 TLB",this::inspect),progress),
                phases,row(cacheLabel,tableLabel,explain));
        process.setSpacing(6);
        var detail=card(row(title("访问明细"),count,gap(),prev,next,export),grow(trace));
        var main=new HBox(14,inputs.panel,grow(new VBox(11,toolbar,lanes,process,grow(detail))));
        var names=List.of("模拟器","性能分析","Belady 实验","历史记录","批量实验","多进程");
        for (Node node:List.of(main,reports.view,reports.belady,historyPage(),batch.view,lab.view)) {
            int index=nav.getChildren().size();
            node.getStyleClass().add("page");
            pages.getChildren().add(node);
            nav.getChildren().add(button(names.get(index),()->select(index)));
        }
        select(0);
        reset();
    }

    private void traceColumns() {
        col(trace,"序号",50,Step::number);
        col(trace,"算法",60,Step::policy);
        col(trace,"逻辑地址",80,s->hex(s.address()));
        col(trace,"页号",49,Step::page);
        col(trace,"偏移",57,Step::offset);
        col(trace,"页框",48,Step::frame);
        col(trace,"物理地址",80,s->hex(s.physical()));
        col(trace,"TLB",65,s->s.status(config.tlb()));
        col(trace,"缺页",48,s->s.fault()?"是":"否");
        col(trace,"淘汰",53,s->s.victim()<0?"—":s.victim());
        col(trace,"耗时 ns",76,Step::elapsed);
        col(trace,"累计 ns",90,Step::total);
        col(trace,"页框快照",110,Step::snapshot);
    }

    private void select(int index) {
        if (lab.view.isVisible() && index!=5) lab.pause();
        if (index==5 && playing) toggle();
        selected=index;
        for (int i=0;i<pages.getChildren().size();i++) {
            var n=pages.getChildren().get(i);
            n.setVisible(index==i);
            n.setManaged(index==i);
            var styles=nav.getChildren().get(i).getStyleClass();
            styles.remove("selected");
            if (index==i) styles.add("selected");
        }
        if (index==1) refreshAnalysis();
        if (index==3) query();
        if (index==5) message("多进程独立实验。点击“一键演示”观察抖动与恢复，或添加进程后启动实验。");
    }

    private void refreshAnalysis() {
        reports.refresh(config==null?null:new Experiment(config,data,status));
    }

    private void message(String text) { notice.setText(text); notice.setTooltip(new Tooltip(text)); }
    private void error(Throwable e) {
        while (e.getCause()!=null) e=e.getCause();
        message("操作失败，"+e.getMessage());
    }

    private void inspect() {
        var s=playing?null:trace.getSelectionModel().getSelectedItem();
        var lane=cards.get(focus.getValue());
        if (s==null && lane.shown==null) { message("请先执行一次阶段微步。"); return; }
        if (inspector==null) inspector=new Inspector(nav.getScene().getWindow());
        if (s!=null) inspector.show(config,s,Phase.ACCESS);
        else inspector.show(config,lane.shown,lane.stage.phase());
    }

    private void reset() {
        if (inspector!=null) inspector.close();
        if (active) finish("已停止");
        generation++;
        data.clear();
        config=null;
        playback=null;
        completed=0;
        status="就绪";
        lanes.getChildren().clear();
        cards.values().forEach(l->{ l.reset(3,inputs.tlb.isSelected()); lanes.getChildren().add(l.box); });
        focus.getItems().setAll(Policy.values());
        focus.setValue(Policy.FIFO);
        paginate(0);
        highlight(null);
        address.setText("—");
        pageInfo.setText("");
        explain.setText("选择上方算法，使用阶段微步逐项查看地址转换与耗时。");
        controls();
        message("已就绪，输入和参数已保留。每次启动均从空内存开始。");
    }

    private void controls() {
        start.setText(playing?"暂停":active?"继续":"开始");
        start.setDisable(busy);
        step.setDisable(busy || playing || waiting);
        micro.setDisable(step.isDisabled());
        stop.setDisable(!active);
        inputs.panel.setDisable(active || busy);
        export.setDisable(data.isEmpty());
        anomaly.setDisable(active || busy);
        batch.run.setDisable(active || busy);
        progress.setText(status+(config==null?"":"   "+completed+" / "+limit()));
        for (var lane:cards.values()) {
            String activity=lane.awaiting?"等待同步":lane.stage==null?"就绪":lane.stage.phase().label;
            if (waiting && workers!=null) activity=workers.activity(lane.policy);
            lane.state.setText(!active?status:playing?activity:"暂停 · "+activity);
        }
    }

    private int limit() { return playback==null?config.input().size():playback.size()/config.policies().size(); }

    private void begin(Config c,List<Step> stored) {
        if (inspector!=null) inspector.close();
        config=c;
        playback=stored;
        generation++;
        workers=stored==null?new ParallelRun(c):null;
        data.clear();
        completed=phase=0;
        active=true;
        waiting=playing=single=false;
        pending=null;
        lanes.getChildren().clear();
        var chosen=focus.getValue();
        cards.values().forEach(lane->lane.shown=null);
        focus.getItems().setAll(c.policies());
        focus.setValue(c.policies().contains(chosen)?chosen:c.policies().getFirst());
        for (var p:c.policies()) {
            var lane=cards.get(p);
            lane.reset(c.frames(),c.tlb());
            lanes.getChildren().add(lane.box);
        }
        address.setText("—");
        pageInfo.setText("");
        if (limit()>500) fast.setSelected(true);
        explain.setText("从空内存开始，等待地址拆分。");
        status="已暂停";
        highlight(null);
        paginate(0);
        controls();
        message((stored==null?"实验":"回放")+"共 "+limit()+" 条地址，"+c.frames()+" 个页框，TLB "+(c.tlb()?"开启":"关闭"));
    }

    private boolean ready() {
        try { if (!active) begin(inputs.read(false),null); return true; }
        catch (Exception e) { error(e); return false; }
    }

    private void toggle() {
        if (playing) {
            playing=false;
            timeline.stop();
            status="已暂停";
            controls();
        } else if (ready()) {
            single=false;
            playing=true;
            status=playback==null?"运行中":"回放中";
            controls();
            timeline.playFromStart();
            tick();
        }
    }

    private void manual(boolean onePhase) {
        if (!ready() || waiting) return;
        single=!onePhase;
        boundary=false;
        if (single) {
            playing=true;
            status="地址单步";
            timeline.playFromStart();
        }
        if (pending==null) request(1,onePhase);
        else consume();
    }

    private void tick() {
        if (!playing || waiting) return;
        boundary=!single && fast.isSelected();
        if (pending==null) request(boundary?Math.min(512,limit()-completed):1,false);
        else consume();
    }

    private void request(int size,boolean manual) {
        int token=generation;
        waiting=true;
        int width=config.policies().size();
        var future=playback==null ? workers.request(size) :
                CompletableFuture.completedFuture(playback.subList(completed*width,(completed+size)*width));
        controls();
        future.whenComplete((result,err)->Platform.runLater(()->{
            if (token!=generation) return;
            waiting=false;
            if (err!=null) { finish("已中断"); error(err); return; }
            pending=result;
            if (playing || manual || size>1) consume();
            else controls();
        }));
    }

    private void consume() {
        int width=config.policies().size();
        var round=pending.subList(pending.size()-width,pending.size());
        var paths=round.stream().map(s->s.stages(config)).toList();
        int end=paths.stream().mapToInt(List::size).max().orElseThrow()-1;
        if (boundary || pending.size()>width) phase=end;
        boolean done=phase==end;
        if (done) {
            for (var s:pending) {
                var lane=cards.get(s.policy());
                lane.stats.add(s);
                lane.previous=s;
            }
            data.addAll(pending);
            completed+=pending.size()/width;
        }
        for (int i=0;i<width;i++) {
            var s=round.get(i);
            var path=paths.get(i);
            int at=Math.min(phase,path.size()-1);
            cards.get(s.policy()).display(s,path.get(at),config.tlb(),done,!done && at==path.size()-1);
        }
        trace.getSelectionModel().clearSelection();
        showFocus();
        phase++;
        if (done) {
            pending=null;
            phase=0;
            paginate((data.size()-1)/PAGE_SIZE);
            trace.scrollTo(trace.getItems().size()-1);
            if (selected==1 && (!fast.isSelected() || completed==limit())) refreshAnalysis();
            if (completed==limit()) { finish(playback==null?"已完成":"回放结束"); return; }
            if (single && playing) toggle();
            else if (playing && fast.isSelected()) Platform.runLater(this::tick);
        }
        controls();
    }

    private void showFocus() {
        var lane=cards.get(focus.getValue());
        if (lane==null || lane.shown==null || config==null) return;
        var current=lane.shown;
        var at=lane.stage;
        var stage=at.phase();
        highlight(stage);
        address.setText(hex(current.address()));
        pageInfo.setText("P"+current.page()+"   +   "+current.offset()+
                (stage==Phase.ACCESS?"   →   "+hex(current.physical()):""));
        int page=current.page();
        boolean changed=stage==Phase.UPDATE || stage==Phase.FILL;
        cacheLabel.setText("TLB  "+(!config.tlb()?"关闭":mapping(at.before().tlbFrame(page),at.after().tlbFrame(page),changed)));
        tableLabel.setText("页表  "+mapping(at.before().frame(page),at.after().frame(page),changed));
        explain.setText(current.explain(stage,config)+(lane.awaiting?"   等待同步":""));
        explain.setTooltip(new Tooltip(explain.getText()));
        if (inspector!=null && inspector.visible()) inspector.show(config,current,stage);
    }

    private String mapping(int before,int after,boolean changed) {
        String value=after<0?"无效":"F"+after;
        return changed && before!=after ? (before<0?"无效":"F"+before)+" → "+value : value;
    }

    private void highlight(Phase value) {
        for (int i=0;i<phases.getChildren().size();i++) {
            var styles=phases.getChildren().get(i).getStyleClass();
            styles.remove("active");
            if (Phase.values()[i]==value) styles.add("active");
        }
        String activeStyle="-fx-background-color:#265fe0; -fx-text-fill:white; -fx-background-radius:4;";
        boolean tlb=config!=null && config.tlb();
        address.setStyle(value==Phase.SPLIT || value==Phase.ACCESS?activeStyle:"");
        pageInfo.setStyle(address.getStyle());
        cacheLabel.setStyle(tlb && (value==Phase.TLB || value==Phase.FILL || value==Phase.UPDATE || value==Phase.RETRY)?activeStyle:"");
        tableLabel.setStyle(value==Phase.TABLE || value==Phase.FAULT || value==Phase.UPDATE || (value==Phase.RETRY && !tlb)?activeStyle:"");
        if (value==null) {
            cacheLabel.setText("TLB  —");
            tableLabel.setText("页表  —");
        }
    }

    private void finish(String state) {
        if (!active) return;
        generation++;
        timeline.stop();
        active=playing=waiting=false;
        pending=null;
        if (workers!=null) workers.close();
        workers=null;
        status=state;
        if (!state.equals("已完成") && !state.equals("回放结束")) {
            for (var p:config.policies()) {
                Lane lane=cards.get(p);
                lane.restore(config);
            }
            if (inspector!=null) inspector.close();
            address.setText("—");
            pageInfo.setText("");
            highlight(null);
            explain.setText("已停止，仅保留完整访问的结果。");
        }
        controls();
        if (selected==1) refreshAnalysis();
        if (playback==null && !data.isEmpty()) {
            var run=new Experiment(config,data,status);
            message(state+"，正在保存 "+data.size()+" 条明细");
            int token=generation;
            async(()->{history.save(List.of(run)); return run;},saved->{
                if (token==generation) message(state+"，已保存 "+saved.steps().size()+" 条明细。可在性能分析中查看结果。");
                if (selected==3) query();
            });
        } else message(state);
    }

    private void paginate(int n) {
        page=Math.max(0,n);
        int start=page*PAGE_SIZE, end=Math.min(data.size(),start+PAGE_SIZE);
        trace.getItems().setAll(data.subList(start,end));
        count.setText(data.isEmpty()?"0 条":(start+1)+"–"+end+" / "+data.size());
        prev.setDisable(start==0);
        next.setDisable(end==data.size());
    }

    private VBox historyPage() {
        filter.setPromptText("页框数");
        filter.setPrefWidth(88);
        date.setPromptText("实验日期");
        date.setEditable(false);
        date.setPrefWidth(152);
        col(records,"编号",55,History.Entry::id);
        col(records,"实验时间",180,History.Entry::time);
        col(records,"批次",65,e->e.batchId()==0?"—":e.batchId());
        col(records,"来源",95,History.Entry::source);
        col(records,"页框",60,History.Entry::frames);
        col(records,"快表",65,r->r.tlb()?"开启":"关闭");
        col(records,"地址数",80,History.Entry::size);
        col(records,"状态",84,History.Entry::state);
        col(records,"所选算法缺页次数 / 访问次数",360,History.Entry::summary);
        return new VBox(14,card(row(title("实验历史"),gap(),date,alg,filter,mode,primary("查询",this::query),
                button("清除筛选",()->{date.setValue(null); filter.clear(); alg.getSelectionModel().selectFirst();
                    mode.getSelectionModel().selectFirst(); query();}))),
                grow(card(muted("查询按算法筛选结果、复跑和回放。载入参数与查看整批始终比较全部算法。"),grow(records),row(button("载入参数",()->load(0)),primary("按原参数复跑",()->load(1)),
                    button("回放记录",()->load(2)),button("查看结果",()->load(3)),button("查看整批",this::openBatch),gap(),muted("存储位置   "+history.file)))));
    }

    private void query() {
        String day=date.getValue()==null?"":date.getValue().toString();
        String p=alg.getSelectionModel().getSelectedIndex()==0?"":alg.getValue();
        int m=mode.getSelectionModel().getSelectedIndex()-1;
        try {
            int f=filter.getText().isBlank()?0:Inputs.number(filter,"页框数",1,64);
            async(()->history.query(day,p,f,m),rows->records.getItems().setAll(rows));
        } catch (Exception e) { error(e); }
    }

    private void load(int action) {
        if (active || busy) { message("请先停止当前实验或等待操作完成"); return; }
        var entry=records.getSelectionModel().getSelectedItem();
        if (entry==null) { message("请先选择一条历史记录"); return; }
        busy=true;
        controls();
        async(()->history.load(entry.id(),entry.selectedPolicy()),run->{
            busy=false;
            reset();
            inputs.load(run.config());
            select(0);
            if (action==0) { message("已载入历史参数。点击开始将对比三种算法。"); return; }
            begin(run.config(),action==1?null:run.steps());
            if (action==3) {
                pending=run.steps();
                boundary=true;
                consume();
                select(1);
            } else toggle();
        });
    }

    private void runBatch() {
        if (active || busy) return;
        try {
            var plan=batch.plan(inputs);
            busy=true;
            controls();
            message("正在计算并保存 "+plan.seeds().size()+" 组实验…");
            async(()->history.saveBatch(plan),this::displayBatch);
        } catch (Exception e) { error(e); }
    }

    private void openBatch() {
        if (busy || active) { message("请先结束当前实验"); return; }
        var entry=records.getSelectionModel().getSelectedItem();
        if (entry==null || entry.batchId()==0) { message("请选择带有批次编号的实验"); return; }
        busy=true;
        controls();
        async(()->history.loadBatch(entry.batchId()),this::displayBatch);
    }

    private void displayBatch(Batch result) {
        busy=false;
        controls();
        batch.show(result);
        select(4);
        message("批次 #"+result.id()+" 共 "+result.samples().size()+" 条算法结果，可在历史记录中回放单组。");
    }

    private void exportBatch() {
        var result=batch.result;
        var dialog=new FileChooser();
        dialog.setInitialFileName("批量实验-"+result.id()+".csv");
        dialog.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV","*.csv"));
        var file=dialog.showSaveDialog(nav.getScene().getWindow());
        if (file!=null) async(()->{ result.csv(file.toPath()); return file; },f->message("已导出至 "+f));
    }

    private void belady() {
        if (active || busy) return;
        try {
            var base=inputs.read(true);
            busy=true;
            controls();
            async(()->{
                var results=IntStream.rangeClosed(1,6).mapToObj(i->Experiment.compute(base.anomaly(i))).toList();
                history.save(results);
                return results;
            },runs->{
                busy=false;
                controls();
                reports.displayBelady(runs);
                message("已保存六组 FIFO 实验，可在历史记录中单独回放。");
            });
        } catch (Exception e) { error(e); }
    }

    private void exportCsv() {
        if (playing) toggle();
        var dialog=new FileChooser();
        dialog.setInitialFileName("分页实验.csv");
        dialog.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV","*.csv"));
        var file=dialog.showSaveDialog(nav.getScene().getWindow());
        if (file!=null) {
            var run=new Experiment(config,data,status);
            async(()->{ History.csv(file.toPath(),run); return file; },f->message("已导出至 "+f));
        }
    }

    private <T> void async(Callable<T> job,Consumer<T> success) {
        io.submit(()->{
            try {
                T result=job.call();
                Platform.runLater(()->success.accept(result));
            } catch (Exception e) {
                Platform.runLater(()->{ busy=false; controls(); error(e); });
            }
        });
    }

    void close() {
        lab.pause();
        if (active) finish("已停止");
        io.shutdown();
    }
}
