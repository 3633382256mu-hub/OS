package com.charging.os;

import java.util.*;
import javafx.scene.chart.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import static com.charging.os.Views.*;
import static com.charging.os.Simulation.*;

final class Reports {
    record Row(String name,Stats s) {}
    final TableView<Row> summary=table("请先运行实验"), pages=table("按逻辑页统计");
    final Label conclusion=new Label("完成一次实验后，在这里查看对比结果。");
    final VBox plots=new VBox(14);
    final VBox view;
    final TableView<Experiment> anomalies=table("点击运行，比较 FIFO 在不同页框数下的表现");
    final LineChart<Number,Number> chart=new LineChart<>(new NumberAxis("页框数",0,7,1),new NumberAxis("缺页次数",0,13,1));
    final Label finding=title("等待实验");
    final VBox belady;
    boolean tlb;

    Reports(Button run) {
        col(summary,"算法",90,Row::name);
        col(summary,"访问",80,r->r.s.count);
        col(summary,"缺页",80,r->r.s.faults);
        col(summary,"缺页率",90,r->percent(r.s,r.s.faults));
        col(summary,"置换",80,r->r.s.replacements);
        col(summary,"TLB 命中",90,r->tlb?r.s.hits:"—");
        col(summary,"命中率",90,r->tlb?percent(r.s,r.s.hits):"—");
        col(summary,"累计 / ns",130,r->r.s.total);
        col(summary,"平均 / ns",110,r->decimal(r.s.average()));
        summary.setMinHeight(132);
        summary.setPrefHeight(132);
        col(pages,"算法 / 页号",140,Row::name);
        col(pages,"访问",80,r->r.s.count);
        col(pages,"缺页",80,r->r.s.faults);
        col(pages,"累计 / ns",130,r->r.s.total);
        col(pages,"平均 / ns",120,r->decimal(r.s.average()));
        var left=card(title("缺页率对比"),plots,conclusion);
        left.setPrefWidth(400);
        conclusion.setWrapText(true);
        view=new VBox(14,card(title("算法性能"),summary,muted("命中率按每条指令的首次 TLB 查询统计，缺页重试不计入分母。")),
                grow(new HBox(14,left,grow(card(title("按逻辑页汇总"),grow(pages))))));
        chart.setLegendVisible(false);
        chart.setAnimated(false);
        chart.setMinHeight(190);
        col(anomalies,"页框数",90,e->e.config().frames());
        col(anomalies,"缺页",75,e->fifo(e).faults);
        col(anomalies,"缺页率",90,e->percent(fifo(e),fifo(e).faults));
        col(anomalies,"累计 / ns",120,e->fifo(e).total);
        var detail=new Label("选择页框数可查看 12 次访问的命中情况");
        detail.setWrapText(true);
        anomalies.getSelectionModel().selectedItemProperty().addListener((o,a,b)->{
            if (b!=null) detail.setText(b.config().frames()+" 页框    "+String.join("  ",b.steps().stream().map(s->s.fault()?"缺":"中").toList()));
            else detail.setText("");
        });
        var side=card(title("逐组结果"),grow(anomalies),detail);
        side.setPrefWidth(450);
        belady=new VBox(14,card(row(title("Belady 异常实验"),gap(),run),
                label("1    2    3    4    1    2    5    1    2    3    4    5","mono"),
                muted("固定 FIFO 和页内偏移 0，沿用模拟器的时间及 TLB 设置。每组独立初始化，仅改变页框数。")),
                grow(new HBox(14,grow(card(title("页框数与缺页次数"),grow(chart))),side)),card(finding));
    }

    private Stats fifo(Experiment e) { return e.stats().get(Policy.FIFO); }
    void displayBelady(List<Experiment> runs) {
        var series=new XYChart.Series<Number,Number>();
        for (var e:runs) series.getData().add(new XYChart.Data<>(e.config().frames(),fifo(e).faults));
        chart.getData().setAll(List.of(series));
        anomalies.getItems().setAll(runs);
        anomalies.getSelectionModel().select(3);
        int three=fifo(runs.get(2)).faults, four=fifo(runs.get(3)).faults;
        finding.setText("3 页框缺页 "+three+" 次，4 页框缺页 "+four+" 次。多一个页框反而多了 "+(four-three)+" 次缺页。");
    }

    void refresh(Experiment run) {
        pages.getItems().clear();
        summary.getItems().clear();
        plots.getChildren().clear();
        if (run==null || run.steps().isEmpty()) { conclusion.setText("请先运行实验"); return; }
        tlb=run.config().tlb();
        Map<String,Stats> map=new TreeMap<>();
        for (var s:run.steps()) map.computeIfAbsent(s.policy()+"   P"+String.format("%02d",s.page()),k->new Stats()).add(s);
        map.forEach((k,v)->pages.getItems().add(new Row(k,v)));
        var stats=run.stats();
        double min=stats.values().stream().mapToDouble(Stats::average).min().orElseThrow();
        List<String> best=new ArrayList<>();
        stats.forEach((p,s)->{
            summary.getItems().add(new Row(p.name(),s));
            var bar=new ProgressBar(s.rate(s.faults)/100);
            bar.setMaxWidth(Double.MAX_VALUE);
            bar.setPrefHeight(12);
            plots.getChildren().add(new VBox(5,row(new Label(p.name()),gap(),muted(percent(s,s.faults))),bar));
            if (s.average()==min) best.add(p.name());
        });
        conclusion.setText("在当前 "+run.config().frames()+" 个页框、"+(tlb?"开启":"关闭")+"快表的条件下，"
                +String.join("、",best)+" 的平均耗时最低，为 "+decimal(min)+" ns。");
    }
}
