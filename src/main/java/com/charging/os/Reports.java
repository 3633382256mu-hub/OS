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
    final Comparison comparison=new Comparison();

    static final class Comparison {
        final ComboBox<Batch.Metric> metric=combo(List.of(Batch.Metric.values()));
        final BarChart<String,Number> chart=new BarChart<>(new CategoryAxis(),new NumberAxis());
        private List<Batch.Summary> values=List.of();

        Comparison() {
            chart.setAnimated(false);
            chart.setLegendVisible(false);
            chart.setMinSize(200,130);
            metric.setOnAction(e->redraw());
        }
        void display(List<Batch.Summary> rows) {
            values=rows;
            var options=rows.stream().map(Batch.Summary::metric).distinct().toList();
            if (!options.equals(metric.getItems())) {
                var prior=metric.getValue();
                metric.getItems().setAll(options);
                if (!options.isEmpty()) metric.setValue(options.contains(prior)?prior:options.getFirst());
            }
            redraw();
        }
        private void redraw() {
            var series=new XYChart.Series<String,Number>();
            for (var row:values) if (row.metric()==metric.getValue()) {
                var bar=new XYChart.Data<String,Number>(row.policy().name(),row.mean());
                bar.nodeProperty().addListener((o,old,node)->{
                    if (node!=null) node.setStyle("-fx-bar-fill:"+color(row.policy())+";");
                });
                series.getData().add(bar);
            }
            chart.getData().setAll(List.of(series));
        }
    }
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
        var left=card(row(title("算法对比"),gap(),comparison.metric),grow(comparison.chart),conclusion);
        left.setPrefWidth(400);
        conclusion.setWrapText(true);
        conclusion.setMinHeight(54);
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
        var metrics=new ArrayList<Batch.Summary>();
        if (run==null || run.steps().isEmpty()) { comparison.display(List.of()); conclusion.setText("请先运行实验"); return; }
        tlb=run.config().tlb();
        Map<String,Stats> map=new TreeMap<>();
        for (var s:run.steps()) map.computeIfAbsent(s.policy()+"   P"+String.format("%02d",s.page()),k->new Stats()).add(s);
        map.forEach((k,v)->pages.getItems().add(new Row(k,v)));
        var stats=run.stats();
        double min=stats.values().stream().mapToDouble(Stats::average).min().orElseThrow();
        List<String> best=new ArrayList<>();
        stats.forEach((p,s)->{
            summary.getItems().add(new Row(p.name(),s));
            for (var metric:Batch.Metric.values()) {
                if (!tlb && metric==Batch.Metric.HIT) continue;
                double value=switch (metric) {
                    case FAULT -> s.rate(s.faults);
                    case HIT -> s.rate(s.hits);
                    case TOTAL -> s.total;
                    case AVERAGE -> s.average();
                };
                metrics.add(new Batch.Summary(p,metric,1,value,value,value));
            }
            if (s.average()==min) best.add(p.name());
        });
        comparison.display(metrics);
        conclusion.setText("在当前 "+run.config().frames()+" 个页框、"+(tlb?"开启":"关闭")+"快表的条件下，"
                +String.join("、",best)+" 的平均耗时最低，为 "+decimal(min)+" ns。");
    }
}
