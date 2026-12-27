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
    private final Timeline timeline=new Timeline(new KeyFrame(Duration.millis(400),e->tick()));
    private final List<Step> data=new ArrayList<>();
    private final Button prev=button("上一页",()->paginate(this.page-1)), next=button("下一页",()->paginate(this.page+1));
    private static final int PAGE_SIZE=120;
    private Config config;
    private ParallelRun workers;
    private List<Step> playback, pending;
    private int completed, phase, page, generation, selected;
    private boolean active, playing, waiting, boundary, busy;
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
        var process=card(row(title("地址变换"),focus,address,pageInfo,gap(),button("页表与 TLB",this::inspect),progress),phases,explain);
        process.setSpacing(6);
        var detail=card(row(title("访问明细"),count,gap(),prev,next,export),grow(trace));
        var main=new HBox(14,inputs.panel,grow(new VBox(11,toolbar,lanes,process,grow(detail))));
        var names=List.of("模拟器","性能分析","Belady 实验","历史记录");
        for (Node node:List.of(main,reports.view,reports.belady,historyPage())) {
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
        if (playing) toggle();
        var s=trace.getSelectionModel().getSelectedItem();
        if (s==null) s=cards.get(focus.getValue()).previous;
        if (s==null) { message("请先执行一次完整访问，或在明细中选择一行。"); return; }
        String[] frames=s.snapshot().split(" ");
        var dialog=new Dialog<Void>();
        dialog.initOwner(nav.getScene().getWindow());
        dialog.setTitle(s.policy()+"   第 "+s.number()+" 次访问完成后");
        TableView<Integer> map=table("");
        col(map,"逻辑页",110,p->"P"+p);
        col(map,"有效位",100,p->Arrays.asList(frames).contains(""+p)?1:0);
        col(map,"物理页框",120,p->{
            int f=Arrays.asList(frames).indexOf(""+p);
            return f<0?"—":"F"+f;
        });
        col(map,"TLB 映射",140,p->{
            int f=Arrays.asList(frames).indexOf(""+p);
            return !config.tlb()?"关闭":f<0?"—":"P"+p+" → F"+f;
        });
        map.getItems().setAll(IntStream.range(0,64).boxed().toList());
        map.getSelectionModel().select(s.page());
        map.scrollTo(s.page());
        map.setPrefSize(500,360);
        dialog.getDialogPane().setContent(new VBox(10,title(hex(s.address())+"   →   "+hex(s.physical())),map));
        dialog.getDialogPane().getButtonTypes().add(new ButtonType("关闭",ButtonBar.ButtonData.CANCEL_CLOSE));
        dialog.showAndWait();
    }

    private void reset() {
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
        focus.setDisable(pending!=null || waiting);
        progress.setText(status+(config==null?"":"   "+completed+" / "+limit()));
        cards.values().forEach(l->l.state.setText(waiting?"计算中":playing?"同步运行":status));
    }

    private int limit() { return playback==null?config.input().size():playback.size()/config.policies().size(); }

    private void begin(Config c,List<Step> stored) {
        config=c;
        playback=stored;
        generation++;
        workers=stored==null?new ParallelRun(c):null;
        data.clear();
        completed=phase=0;
        active=true;
        waiting=playing=false;
        pending=null;
        lanes.getChildren().clear();
        var chosen=focus.getValue();
        focus.getItems().setAll(c.policies());
        focus.setValue(c.policies().contains(chosen)?chosen:c.policies().getFirst());
        for (var p:c.policies()) {
            var lane=cards.get(p);
            lane.reset(c.frames(),c.tlb());
            lanes.getChildren().add(lane.box);
        }
        if (limit()>500) fast.setSelected(true);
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
            playing=true;
            status=playback==null?"运行中":"回放中";
            controls();
            timeline.playFromStart();
            tick();
        }
    }

    private void manual(boolean onePhase) {
        if (!ready() || waiting) return;
        boundary=!onePhase;
        if (pending==null) request(1,true);
        else consume();
    }

    private void tick() {
        if (!playing || waiting) return;
        boundary=fast.isSelected();
        if (pending==null) request(boundary?Math.min(512,limit()-completed):1,false);
        else consume();
    }

    private void request(int size,boolean manual) {
        int token=generation;
        waiting=true;
        controls();
        int width=config.policies().size();
        var future=playback==null ? workers.request(size) :
                CompletableFuture.completedFuture(playback.subList(completed*width,(completed+size)*width));
        future.whenComplete((result,err)->Platform.runLater(()->{
            if (token!=generation) return;
            waiting=false;
            if (err!=null) { finish("已中断"); error(err); return; }
            pending=result;
            if (playing || manual) consume();
            else controls();
        }));
    }

    private void consume() {
        int width=config.policies().size();
        var current=pending.get(pending.size()-width+config.policies().indexOf(focus.getValue()));
        var path=current.phases(config.tlb());
        if (boundary || pending.size()>width) phase=path.size()-1;
        var stage=path.get(phase++);
        highlight(stage);
        address.setText(hex(current.address()));
        pageInfo.setText("P"+current.page()+"   +   "+current.offset());
        explain.setText(current.policy()+"    "+stage.label+"    "+current.explain(stage,config));
        if (stage==Phase.UPDATE) cards.get(current.policy()).update(current,config.tlb());
        if (stage==Phase.ACCESS) {
            for (var s:pending) {
                var lane=cards.get(s.policy());
                lane.stats.add(s);
                lane.previous=s;
            }
            data.addAll(pending);
            completed+=pending.size()/width;
            pending=null;
            phase=0;
            for (var p:config.policies()) {
                var l=cards.get(p);
                l.update(l.previous,config.tlb());
            }
            paginate((data.size()-1)/PAGE_SIZE);
            trace.scrollTo(trace.getItems().size()-1);
            if (selected==1 && (!fast.isSelected() || completed==limit())) refreshAnalysis();
            if (completed==limit()) { finish(playback==null?"已完成":"回放结束"); return; }
            if (playing && fast.isSelected()) Platform.runLater(this::tick);
        }
        controls();
    }

    private void highlight(Phase value) {
        for (int i=0;i<phases.getChildren().size();i++) {
            var styles=phases.getChildren().get(i).getStyleClass();
            styles.remove("active");
            if (Phase.values()[i]==value) styles.add("active");
        }
        address.setStyle(value==Phase.SPLIT || value==Phase.ACCESS?"-fx-text-fill:#265fe0; -fx-font-weight:bold;":"");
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
                if (lane.previous==null) lane.reset(config.frames(),config.tlb());
                else lane.update(lane.previous,config.tlb());
            }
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
        col(records,"来源",95,History.Entry::source);
        col(records,"页框",60,History.Entry::frames);
        col(records,"快表",65,r->r.tlb()?"开启":"关闭");
        col(records,"地址数",80,History.Entry::size);
        col(records,"状态",84,History.Entry::state);
        col(records,"各算法缺页次数 / 访问次数",360,History.Entry::summary);
        return new VBox(14,card(row(title("实验历史"),gap(),date,alg,filter,mode,primary("查询",this::query),
                button("清除筛选",()->{date.setValue(null); filter.clear(); alg.getSelectionModel().selectFirst();
                    mode.getSelectionModel().selectFirst(); query();}))),
                grow(card(grow(records),row(button("载入参数",()->load(0)),primary("按原参数复跑",()->load(1)),
                    button("回放记录",()->load(2)),button("查看结果",()->load(3)),gap(),muted("存储位置   "+history.file)))));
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
        async(()->history.load(entry.id()),run->{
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
        if (active) finish("已停止");
        io.shutdown();
    }
}
