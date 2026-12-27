package com.charging.os;

import java.util.*;
import java.util.stream.IntStream;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Window;
import static com.charging.os.Simulation.*;
import static com.charging.os.Views.*;

/** 运行中跟随当前阶段，暂停时也可选择明细并逐阶段检查历史快照。 */
final class Inspector {
    private final Dialog<Void> dialog=new Dialog<>();
    private final ComboBox<String> phases=new ComboBox<>();
    private final CheckBox before=new CheckBox("操作前");
    private final TableView<Integer> table=table("");
    private final Label heading=title(""), detail=new Label();
    private final int[] frames=new int[64];
    private Config config;
    private Step step;
    private List<Stage> stages;
    private State state;

    Inspector(Window owner) {
        dialog.initOwner(owner);
        dialog.initModality(Modality.NONE);
        dialog.setTitle("页表与 TLB");
        col(table,"逻辑页",90,p->"P"+p);
        col(table,"有效位",85,p->frames[p]<0?0:1);
        col(table,"物理页框",105,p->frames[p]<0?"—":"F"+frames[p]);
        col(table,"TLB 映射",135,p->!config.tlb()?"关闭":
                (state.cached() & (1L<<p))==0?"—":"P"+p+" → F"+frames[p]);
        col(table,"本次访问",110,p->p==step.page()?"目标页":p==step.victim()?"被替换页":"");
        table.getItems().setAll(IntStream.range(0,64).boxed().toList());
        table.setPrefSize(540,360);
        phases.setOnAction(e->refresh());
        before.setOnAction(e->refresh());
        var pane=dialog.getDialogPane();
        pane.setContent(new VBox(12,heading,row(phases,before),detail,table));
        pane.getButtonTypes().add(new ButtonType("关闭",ButtonBar.ButtonData.CANCEL_CLOSE));
    }

    boolean visible() { return dialog.isShowing(); }
    void close() { dialog.close(); }

    void show(Config c,Step s,Phase phase) {
        config=c;
        step=s;
        stages=s.stages(c);
        heading.setText(s.policy()+"   第 "+s.number()+" 次访问   "+Sequences.hex(s.address())+"   P"+s.page());
        phases.getItems().setAll(stages.stream().map(a->a.phase().label).toList());
        phases.setValue(phase.label);
        refresh();
        if (!visible()) dialog.show();
        table.getSelectionModel().select(s.page());
        table.scrollTo(Math.max(0,s.page()-3));
    }

    private void refresh() {
        int i=phases.getSelectionModel().getSelectedIndex();
        if (i<0 || i>=stages.size()) return;
        var stage=stages.get(i);
        state=before.isSelected()?stage.before():stage.after();
        Arrays.fill(frames,-1);
        String[] pages=state.frames().split(" ");
        for (int f=0;f<pages.length;f++) if (!pages[f].equals("–")) frames[Integer.parseInt(pages[f])]=f;
        detail.setText((before.isSelected()?"操作前":"操作后")+"    "+step.explain(stage.phase(),config));
        table.refresh();
    }
}
