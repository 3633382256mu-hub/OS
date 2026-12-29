package com.charging.os;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import java.util.stream.*;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.chart.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.util.Duration;
import static com.charging.os.Views.*;
import static com.charging.os.MemoryLab.*;
import static com.charging.os.LabSession.Action.*;
import static com.charging.os.Simulation.Policy;

final class LabView {
    private static final String[] COLORS={"#285fd5","#07846f","#8350c9","#b64b17","#a62f63","#126c86","#52692c","#734933"};
    final VBox view;
    private final Consumer<String> message;
    private final ExecutorService io;
    private final History history;
    private LabSession session=new LabSession();
    private boolean syncing,demo;
    private final Timeline timer=new Timeline(new KeyFrame(Duration.millis(70),e->advance(7*speedFactor())));
    private final Button play=primary("启动实验",this::toggle),step=button("单拍",()->advance(1)),
            take=button("手动接管",this::takeOver),save=button("保存实验",this::save),
            export=button("导出曲线",this::export),add=button("添加进程",this::addJob),
            manual=button("手工地址",this::manualJob),
            suspend=button("挂起所选",()->switchJob(false)),resume=button("恢复所选",()->switchJob(true));
    private final ComboBox<String> speed=combo(List.of("1×","2×","4×","8×"));
    private final ComboBox<Integer> frames=combo(IntStream.rangeClosed(2,MAX_FRAMES).boxed().toList()),
            pages=combo(IntStream.rangeClosed(2,64).boxed().toList());
    private final ComboBox<Policy> policy=combo(List.of(Policy.LRU,Policy.FIFO));
    private final ComboBox<Scope> scope=combo(List.of(Scope.values()));
    private final ComboBox<Pattern> pattern=combo(List.of(Pattern.values()));
    private final CheckBox auto=new CheckBox("自动控制");
    private final Label clock=muted(""),status=label("","tag"),cpu=label("","value"),disk=label("","value"),
            fault=label("","value"),throughput=label("","value"),memory=label("","value"),working=label("","value"),
            activity=muted(""),transfer=muted(""),queue=new Label(),summary=new Label(),window=muted("");
    private final TableView<Job> jobs=table("");
    private final GridPane grid=new GridPane();
    private final ListView<String> events=new ListView<>();
    private final NumberAxis x=new NumberAxis(0,4500,500);
    private final LineChart<Number,Number> chart=new LineChart<>(x,new NumberAxis(0,100,25));
    private int plotted;

    LabView(History history,ExecutorService io,Consumer<String> message) {
        this.history=history;
        this.io=io;
        this.message=message;
        timer.setCycleCount(Animation.INDEFINITE);
        speed.setValue("2×");
        speed.setId("labSpeed");
        pages.setValue(4);
        frames.setOnAction(e->change(FRAMES,"",frames.getValue()));
        scope.setOnAction(e->change(SCOPE,scope.getValue().name(),0));
        policy.setOnAction(e->change(POLICY,policy.getValue().name(),0));
        auto.setOnAction(e->change(CONTROL,"",auto.isSelected()?1:0));
        auto.setTooltip(new Tooltip("连续检测到抖动时，挂起工作集最大的进程。释放内存后重新评估。"));
        var controls=row(primary("一键演示",()->start(LabSession.demo(),true)),play,step,speed,
                button("重置实验",()->start(new LabSession(),false)),take,clock,gap(),
                button("对照实验",this::compare),save,button("实验记录",this::records),export,button("说明",this::help));
        var setup=row(title("内存竞争"),new Label("总页框"),frames,scope,policy,auto,gap(),status);
        var metrics=row(metric("CPU 利用率",cpu),gap(),metric("磁盘利用率",disk),gap(),
                metric("缺页率",fault),gap(),metric("完成 / 100 拍",throughput),gap(),
                metric("已用 / 总页框",memory),gap(),metric("工作集总页数",working));
        var top=card(setup,metrics);
        top.getStyleClass().add("lab-top");
        configureTable();
        manual.setTooltip(new Tooltip("输入逻辑地址来新建进程，启动前也可替换所选进程的访问序列。"));
        var jobTools=row(title("进程"),pattern,muted("页数"),pages,add,manual,gap(),suspend,resume);
        jobTools.setSpacing(5);
        var process=card(jobTools,grow(jobs),row(activity,gap(),transfer));
        grid.setHgap(5);
        grid.setVgap(5);
        for (int i=0;i<6;i++) {
            var c=new ColumnConstraints();
            c.setPercentWidth(100.0/6);
            grid.getColumnConstraints().add(c);
        }
        var scroller=new ScrollPane(grid);
        scroller.setFitToWidth(true);
        scroller.setMinHeight(68);
        scroller.setPrefHeight(98);
        queue.setMinWidth(0);
        queue.setTooltip(new Tooltip("单磁盘先来先服务。队首为当前调页进程，括号中是剩余服务拍数。"));
        var map=card(row(title("共享物理内存"),gap(),muted("页框号  /  进程 · 页号")),grow(scroller),
                row(muted("磁盘队列"),queue));
        var left=new VBox(10,grow(process),map);
        configureChart();
        summary.setWrapText(true);
        summary.setMinHeight(38);
        var legend=row(legend("CPU %","#285fd5"),legend("缺页 %","#ce4444"),
                legend("磁盘 %","#8450cb"),legend("完成数","#008678"));
        legend.setAlignment(Pos.CENTER);
        var trends=card(row(title("系统负载"),gap(),window),grow(chart),legend,summary);
        events.setFocusTraversable(false);
        events.setPrefHeight(108);
        events.setMinHeight(55);
        events.setFixedCellSize(25);
        var log=card(row(title("调度事件"),gap(),muted("最新在上")),grow(events));
        var right=new VBox(10,grow(trends),log);
        left.setPrefWidth(675);
        right.setPrefWidth(520);
        left.setMinWidth(554);
        right.setMinWidth(375);
        view=new VBox(10,controls,top,grow(new HBox(12,grow(left),grow(right))));
        view.getStyleClass().add("lab");
        render();
    }

    private VBox metric(String name,Label value) { return new VBox(2,muted(name),value); }

    private void configureTable() {
        col(jobs,"进程",54,Job::name);
        col(jobs,"模式 / 页",90,j->j.mode()+" / "+j.pages);
        col(jobs,"状态",90,j->session.lab.status(j));
        col(jobs,"待访页",60,j->j.suspended?"—":j.page);
        col(jobs,"驻留 / 配额",90,j->j.resident+" / "+(session.lab.scope==Scope.LOCAL?j.quota:"共享"));
        col(jobs,"工作集",60,j->j.working);
        col(jobs,"完成",65,j->j.completed);
        col(jobs,"累计缺页率",92,j->j.attempts==0?"—":decimal(j.rate())+"%");
        jobs.setPrefHeight(205);
        jobs.setFixedCellSize(29);
        jobs.setRowFactory(t->new TableRow<>() {
            @Override protected void updateItem(Job j,boolean empty) {
                super.updateItem(j,empty);
                setStyle(empty || j==null?"":"-fx-border-color:transparent transparent transparent "+COLORS[j.id-1]+"; -fx-border-width:0 0 0 4;");
                setTooltip(empty || j==null?null:new Tooltip(j.name()+"   缺页 "+j.faults+" / "+j.attempts+"   累计阻塞 "+j.blockedTicks+" 拍"
                        +(j.addresses.isEmpty()?"":"\n待访地址 "+Sequences.hex(j.address())+"，序列共 "+j.addresses.size()+" 条")));
            }
        });
        jobs.getSelectionModel().selectedItemProperty().addListener((o,a,b)->buttons());
    }

    private Label legend(String text,String color) {
        var label=muted("● "+text);
        label.setStyle("-fx-text-fill:"+color);
        return label;
    }

    private void configureChart() {
        chart.setAnimated(false);
        chart.setCreateSymbols(false);
        chart.setLegendVisible(false);
        chart.setMinSize(250,104);
        chart.setPrefHeight(270);
        x.setMinorTickVisible(false);
        chart.getStyleClass().add("load-chart");
        resetSeries();
    }

    private void resetSeries() {
        // 重建系列，清除 JavaFX 折线图在空数据时可能保留的旧路径。
        plotted=0;
        chart.getData().clear();
        for (String name:List.of("CPU %","缺页 %","磁盘 %","完成数")) {
            var series=new XYChart.Series<Number,Number>();
            series.setName(name);
            chart.getData().add(series);
        }
    }

    private void plot() {
        var samples=session.lab.samples;
        if (plotted==samples.size()) return;
        int end=Math.max(4500,samples.size()*WINDOW);
        x.setUpperBound(end);
        x.setLowerBound(end-4500);
        while (plotted<samples.size()) {
            var s=samples.get(plotted++);
            double[] values={s.cpu(),s.rate(),s.disk(),s.completed()};
            for (int i=0;i<values.length;i++) {
                var points=chart.getData().get(i).getData();
                points.add(new XYChart.Data<>(s.tick(),values[i]));
                if (points.size()>46) points.removeFirst();
            }
        }
    }

    private int speedFactor() { return 1<<speed.getSelectionModel().getSelectedIndex(); }
    private boolean playing() { return timer.getStatus()==Animation.Status.RUNNING; }

    private void start(LabSession next,boolean isDemo) {
        timer.stop();
        session=next;
        demo=isDemo;
        resetSeries();
        x.setLowerBound(0);
        x.setUpperBound(4500);
        jobs.getItems().clear();
        if (session.replay && !session.finished()) timer.playFromStart();
        render();
        message.accept(isDemo?"演示从两个进程开始，第 3,000 拍开启自动控制。可暂停或接管。":
                session.replay?"正在按原时钟回放多进程实验。":"已重置。可更改页框数、切换策略或添加进程。");
    }

    void pause() {
        timer.stop();
        buttons();
    }
    private void toggle() {
        if (playing()) pause();
        else { timer.playFromStart(); buttons(); }
    }
    private void advance(int count) {
        session.advance(count);
        if (session.finished()) {
            timer.stop();
            message.accept(demo?"演示完成。可保存实验或手动接管，尝试恢复进程。":"本次模拟已结束。");
        }
        render();
    }
    private void takeOver() {
        pause();
        session.takeOver();
        demo=false;
        render();
        message.accept("已接管，后续演示操作已取消。可更改策略或调整页框。");
    }
    private void addJob() { change(ADD,pattern.getValue().name(),pages.getValue()); }
    private void manualJob() {
        pause();
        var selected=jobs.getSelectionModel().getSelectedItem();
        var editor=new AddressEditor(view.getScene().getWindow(),"按输入顺序循环访问。启动前可替换所选进程的序列，启动后只能新建进程。");
        if (selected!=null && session.lab.tick==0)
            editor.action("应用到 "+selected.name(),data->setAddresses(selected.id,data));
        if (!add.isDisabled()) editor.action("新建进程",data->setAddresses(0,data));
        editor.show();
    }
    private void setAddresses(int id,List<Integer> data) {
        session.change(ADDRESSES,Sequences.format(data),id);
        int target=id==0?session.lab.jobs.size():id;
        render();
        jobs.getSelectionModel().select(target-1);
        message.accept("P"+target+" 将循环访问 "+data.size()+" 条手工输入的逻辑地址。");
    }
    private void switchJob(boolean wake) {
        Job job=jobs.getSelectionModel().getSelectedItem();
        if (job!=null) change(wake?RESUME:SUSPEND,"",job.id);
    }
    private void change(LabSession.Action action,String arg,int value) {
        if (syncing) return;
        try { session.change(action,arg,value); }
        catch (IllegalArgumentException ex) { message.accept(ex.getMessage()); }
        render();
    }

    private void buttons() {
        var m=session.lab;
        boolean locked=session.replay || session.finished();
        play.setText(playing()?"暂停实验":m.tick==0?"启动实验":"继续实验");
        play.setDisable(session.finished());
        step.setDisable(session.finished() || playing());
        take.setManaged(session.replay);
        take.setVisible(session.replay);
        for (Control c:List.of(frames,scope,policy,auto,pattern,pages)) c.setDisable(locked);
        add.setDisable(locked || m.jobs.size()>=MAX_JOBS || m.active()>=m.frames.length);
        Job j=jobs.getSelectionModel().getSelectedItem();
        manual.setDisable(locked || (add.isDisabled() && (m.tick!=0 || j==null)));
        suspend.setDisable(locked || j==null || j.suspended || m.active()==1);
        resume.setDisable(locked || j==null || !j.suspended || m.active()>=m.frames.length);
        save.setDisable(m.tick==0);
        export.setDisable(m.samples.isEmpty());
    }

    private void render() {
        var m=session.lab;
        syncing=true;
        frames.setValue(m.frames.length);
        policy.setValue(m.policy);
        scope.setValue(m.scope);
        auto.setSelected(m.automatic);
        syncing=false;
        clock.setText((demo?"演示  ":session.replay?"回放  ":"")+m.tick+" 拍");
        memory.setText(m.occupied()+" / "+m.frames.length);
        working.setText(""+m.demand());
        Sample s=m.samples.isEmpty()?null:m.samples.getLast();
        cpu.setText(s==null?"—":s.cpu()+"%");
        disk.setText(s==null?"—":s.disk()+"%");
        fault.setText(s==null?"—":decimal(s.rate())+"%");
        throughput.setText(s==null?"—":s.completed()+"");
        window.setText(s==null?"每 100 拍采样一次":"第 "+(s.tick()-99)+"–"+s.tick()+" 拍");
        boolean over=m.demand()>m.frames.length;
        status.setText((m.stressed?"检测到抖动":over?"工作集超过内存":s==null?"等待采样":s.stressed() || s.active()!=m.active()?"重新采样中":"未检测到抖动")
                +"    "+m.active()+" / "+m.jobs.size()+" 个进程活动");
        status.setStyle(m.stressed?"-fx-background-color:#ffe4e0;-fx-text-fill:#b82e20;":
                over?"-fx-background-color:#fff0d5;-fx-text-fill:#995000;":"-fx-background-color:#e1f5ef;-fx-text-fill:#087451;");
        if (!jobs.getItems().equals(m.jobs)) {
            jobs.getItems().setAll(m.jobs);
            jobs.getSelectionModel().selectLast();
        }
        jobs.refresh();
        activity.setText("CPU   "+m.lastAccess);
        transfer.setText("最近调入   "+m.lastTransfer);
        updateFrames();
        queue.setText(m.disk.isEmpty()?"空闲":m.disk.stream().map(j->j.name()+"·"+j.page+
                (j==m.disk.peek()?" ("+(m.remaining==0?IO_TICKS:m.remaining)+" 拍)":"")).collect(Collectors.joining("   ←   ")));
        if (!Objects.equals(m.events.peekFirst(),events.getItems().isEmpty()?null:events.getItems().getFirst())) {
            events.getItems().setAll(m.events);
            events.scrollTo(0);
        }
        summary.setText(interpretation());
        plot();
        buttons();
    }

    private void updateFrames() {
        var frames=session.lab.frames;
        if (grid.getChildren().size()!=frames.length) {
            grid.getChildren().clear();
            for (int i=0;i<frames.length;i++) {
                var tile=label("","lab-frame");
                tile.setMaxWidth(Double.MAX_VALUE);
                tile.setAlignment(Pos.CENTER);
                grid.add(tile,i%6,i/6);
            }
        }
        for (int i=0;i<frames.length;i++) {
            var tile=(Label)grid.getChildren().get(i);
            var f=frames[i];
            tile.setText("F"+i+"  "+(f==null?"空闲":f.label()));
            var color=f==null?"#75859a":COLORS[f.owner().id-1];
            tile.setStyle("-fx-background-color:"+color+"19;-fx-text-fill:"+color+";"+
                    (f!=null && f.pinned()?"-fx-border-color:"+color+";":""));
        }
    }

    private String interpretation() {
        var m=session.lab;
        if (demo && session.finished()) {
            var before=m.samples.subList(25,30);
            var after=m.samples.subList(40,45);
            return "控制前后每 100 拍平均完成 "+mean(before)+" → "+mean(after)+" 次访问，活动进程由 "
                    +before.getLast().active()+" 个降至 "+after.getLast().active()+" 个。";
        }
        if (demo && m.tick>=3000) return m.active()==3?"现有工作集已能同时驻留，观察吞吐量能否持续恢复。":
                "自动控制已开启。每次挂起一个进程，重新采样后再决定是否继续干预。";
        if (m.stressed) return m.active()==1?"单个进程仍在频繁调页，请增加页框或缩小访问范围。":
                "重复缺页、磁盘繁忙且 CPU 空闲。可挂起进程、增加页框或开启自动控制。";
        if (demo) return m.tick<1400?"每个进程循环访问 4 页。三个进程的工作集恰好装入 12 个页框。":
                "继续增加进程，观察磁盘队列和 CPU 利用率。";
        if (!m.samples.isEmpty() && m.samples.getLast().cpu()>=85 && m.samples.getLast().disk()>=85)
            return "CPU 与磁盘同时繁忙。比较进程的完成次数和累计缺页率，观察是否有进程长期等待调页。";
        return "工作集统计各进程最近 16 次访问的不同页数。框内标注进程和页号，描边表示等待重试。";
    }
    private String mean(List<Sample> samples) {
        return decimal(samples.stream().mapToInt(Sample::completed).average().orElse(0));
    }

    private <T> void storage(Callable<T> task,Consumer<T> done) {
        io.submit(()->{
            try {
                T result=task.call();
                Platform.runLater(()->done.accept(result));
            } catch (Exception ex) {
                Platform.runLater(()->message.accept("多进程实验操作失败，"+ex.getMessage()));
            }
        });
    }
    private void compare() {
        pause();
        storage(LabSession::compare,rows->{
            if (!view.isVisible()) return;
            var dialog=new Dialog<ButtonType>();
            dialog.initOwner(view.getScene().getWindow());
            dialog.setTitle("多进程对照实验");
            TableView<LabSession.Comparison> results=table("");
            col(results,"负载",86,LabSession.Comparison::load);
            col(results,"范围",86,LabSession.Comparison::scope);
            col(results,"算法",64,LabSession.Comparison::policy);
            col(results,"自动控制",74,r->r.control()?"开启":"关闭");
            col(results,"最终活动",78,LabSession.Comparison::active);
            col(results,"CPU",70,r->decimal(r.cpu())+"%");
            col(results,"磁盘",70,r->decimal(r.disk())+"%");
            col(results,"缺页率",78,r->decimal(r.fault())+"%");
            col(results,"完成访问",84,LabSession.Comparison::throughput);
            col(results,"跨进程淘汰",98,LabSession.Comparison::cross);
            results.getItems().setAll(rows);
            results.setPrefSize(856,398);
            var detail=new Label();
            results.getSelectionModel().selectedItemProperty().addListener((o,a,b)->{
                if (b==null) { detail.setText(""); return; }
                var text=new StringJoiner("     ");
                for (int i=0;i<b.byJob().size();i++) text.add("P"+(i+1)+"  "+b.byJob().get(i));
                detail.setText("所选组各进程完成次数     "+text);
            });
            results.getSelectionModel().select(1);
            var replay=new ButtonType("回放所选",ButtonBar.ButtonData.OK_DONE);
            var pane=dialog.getDialogPane();
            pane.getButtonTypes().addAll(replay,new ButtonType("关闭",ButtonBar.ButtonData.CANCEL_CLOSE));
            pane.lookupButton(replay).disableProperty().bind(results.getSelectionModel().selectedItemProperty().isNull());
            pane.setContent(new VBox(10,title("12 个页框，比较第 3,001 至 4,500 拍"),
                    new Label("过载组逐步增至 5 个进程，每个循环访问 4 页。开启控制的组在第 3,000 拍开始干预。"),
                    new Label("需求不均组的四个进程分别循环访问 4、4、2、2 页。局部置换均分配额，全局置换共享内存。"),
                    results,detail,muted("完成访问和跨进程淘汰为区间总数。注意比较最终活动进程数，回放会替换当前进度。")));
            dialog.showAndWait().filter(b->b==replay).ifPresent(b->
                    start(LabSession.replay(results.getSelectionModel().getSelectedItem().replay()),false));
        });
    }

    private void save() {
        pause();
        var recording=session.recording();
        var m=session.lab;
        var text=m.jobs.size()+" 个进程，"+m.frames.length+" 页框，"+m.scope+" "+m.policy;
        storage(()->{ history.saveLab(recording,text); return recording.ticks(); },
                ticks->message.accept("已保存 "+ticks+" 拍，可在多进程页的“实验记录”中回放。"));
    }
    private void records() {
        pause();
        storage(history::labEntries,list->{
            if (list.isEmpty()) { message.accept("请先运行并保存一次多进程实验。"); return; }
            if (!view.isVisible()) return;
            var dialog=new ChoiceDialog<>(list.getFirst(),list);
            dialog.initOwner(view.getScene().getWindow());
            dialog.setTitle("多进程实验记录");
            dialog.setHeaderText("选择实验回放，将替换当前进度");
            dialog.showAndWait().ifPresent(entry->start(LabSession.replay(entry.recording()),false));
        });
    }
    private void export() {
        pause();
        var picker=new FileChooser();
        picker.setInitialFileName("多进程负载.csv");
        picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV","*.csv"));
        var file=picker.showSaveDialog(view.getScene().getWindow());
        if (file==null) return;
        var samples=List.copyOf(session.lab.samples);
        storage(()->{ LabSession.csv(file.toPath(),samples); return file; },f->message.accept("已导出至 "+f));
    }
    private void help() {
        pause();
        var dialog=new Alert(Alert.AlertType.INFORMATION);
        dialog.initOwner(view.getScene().getWindow());
        dialog.setTitle("多进程内存实验说明");
        dialog.setHeaderText("单 CPU 轮转，单磁盘先来先服务");
        dialog.setContentText("""
                每拍 100 ns，CPU 执行一次访存尝试。缺页时进程阻塞，磁盘调页需 20 拍，调入后重试。CPU 与磁盘可并行。重试不重复计入缺页率。

                局部置换按活动进程均分页框，余数优先给编号小的进程。全局置换允许跨进程淘汰。热点模式以 85% 概率从前两页中选择，顺序扫描每页连续访问四次。

                每 100 拍统计一次。连续三个窗口出现重复缺页、缺页率 ≥ 50%、磁盘利用率 ≥ 85% 且 CPU 利用率 < 50% 时告警。改变配置后跳过首个窗口。自动控制每次挂起一个工作集最大的进程，恢复需手动操作。

                “单拍”可逐步观察阻塞、排队和重试。点击进程行可挂起或恢复。切换页面会暂停。演示、重置和载入将替换当前进度，需要保留时请先保存。""");
        dialog.getDialogPane().setPrefWidth(555);
        dialog.showAndWait();
    }
}
