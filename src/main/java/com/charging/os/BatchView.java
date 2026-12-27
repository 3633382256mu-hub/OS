package com.charging.os;

import java.util.*;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import static com.charging.os.Views.*;
import static com.charging.os.Batch.*;

final class BatchView {
    final ComboBox<String> type=combo(TYPES);
    final TextField length=new TextField("1000"), seeds=new TextField("1 2 3 4 5"), repeats=new TextField("5");
    final Button run,export;
    final Label description=muted("运行后自动保存，可在历史记录中按批次查看"), finding=new Label();
    final TableView<Summary> table=table("选择种子并运行，比较三种算法");
    final Reports.Comparison comparison=new Reports.Comparison();
    final VBox view;
    Batch result;

    BatchView(Runnable start,Runnable save) {
        run=primary("运行批量实验",start);
        export=button("导出批次 CSV",save);
        export.setDisable(true);
        length.setPrefColumnCount(6);
        repeats.setPrefColumnCount(4);
        var random=row(new Label("每组地址数"),length,new Label("种子"),grow(seeds));
        var fixed=row(new Label("重复次数"),repeats);
        var hint=muted("");
        Runnable change=()->{
            boolean same=type.getValue().equals(FIXED);
            random.setVisible(!same); random.setManaged(!same);
            fixed.setVisible(same); fixed.setManaged(same);
            hint.setText((same?"原样重复模拟器中的地址序列。":"范围 0000H–3FFFH，局部性模式以 85% 概率访问 P1、P2、P3。种子用空格或逗号分隔。")
                    +"沿用模拟器的页框、计时和 TLB 设置。");
        };
        type.setOnAction(e->change.run());
        change.run();
        col(table,"指标",140,Summary::metric);
        col(table,"算法",66,Summary::policy);
        col(table,"组数",54,Summary::count);
        col(table,"均值",115,s->format(s.mean()));
        col(table,"最小值",115,s->format(s.min()));
        col(table,"最大值",115,s->format(s.max()));
        var side=card(row(title("各组均值"),gap(),comparison.metric),grow(comparison.chart));
        side.setPrefWidth(380);
        side.setMinWidth(280);
        finding.setWrapText(true);
        view=new VBox(12,card(row(title("批量实验"),type,grow(random),fixed,gap(),run),hint),
                grow(new HBox(12,grow(card(row(title("批次统计"),description,gap(),export),grow(table))),side)),
                card(finding));
    }

    private String format(double d) { return String.format(Locale.ROOT,"%.2f",d); }

    Plan plan(Inputs inputs) {
        if (type.getValue().equals(FIXED)) {
            var base=inputs.read(false);
            int n=Inputs.number(repeats,"重复次数",1,50);
            return new Plan(base,FIXED,base.input().size(),Collections.nCopies(n,base.seed()));
        }
        try {
            var values=Arrays.stream(seeds.getText().strip().split("[,，、\\s]+")).map(Long::parseLong).toList();
            return new Plan(inputs.read(List.of(0),false),type.getValue(),
                    Inputs.number(length,"每组地址数",1,Sequences.LIMIT),values);
        } catch (NumberFormatException e) { throw new IllegalArgumentException("种子须为用空格或逗号分隔的 64 位整数"); }
    }

    void show(Batch batch) {
        result=batch;
        var first=batch.samples().getFirst();
        description.setText("#"+batch.id()+"   "+first.source()+"   "+first.frames()+" 页框   每组 "+first.count()
                +" 条   TLB "+(first.tlb()?"开":"关"));
        table.getItems().setAll(batch.summary());
        comparison.display(batch.summary());
        finding.setText(batch.conclusion());
        export.setDisable(false);
    }
}
