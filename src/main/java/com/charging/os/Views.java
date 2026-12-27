package com.charging.os;

import java.util.*;
import java.util.function.Function;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import static com.charging.os.Simulation.*;
import static com.charging.os.Sequences.*;

final class Views {
    static Label label(String s,String style) {
        Label l=new Label(s);
        l.getStyleClass().add(style);
        return l;
    }
    static Label title(String s) { return label(s,"title"); }
    static Label muted(String s) { return label(s,"muted"); }
    static Button button(String s,Runnable action) {
        Button b=new Button(s);
        b.setOnAction(e->action.run());
        return b;
    }
    static Button primary(String s,Runnable action) {
        var b=button(s,action);
        b.getStyleClass().add("primary");
        return b;
    }
    static Region gap() {
        Region n=new Region();
        HBox.setHgrow(n,Priority.ALWAYS);
        return n;
    }
    static HBox row(Node... nodes) {
        HBox h=new HBox(8,nodes);
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }
    static VBox card(Node... nodes) {
        var box=new VBox(10,nodes);
        box.getStyleClass().add("card");
        return box;
    }
    static <N extends Node> N grow(N n) {
        VBox.setVgrow(n,Priority.ALWAYS);
        HBox.setHgrow(n,Priority.ALWAYS);
        return n;
    }
    static <T> ComboBox<T> combo(List<T> list) {
        ComboBox<T> c=new ComboBox<>();
        c.getItems().setAll(list);
        c.getSelectionModel().selectFirst();
        return c;
    }
    static <T> TableView<T> table(String empty) {
        var t=new TableView<T>();
        t.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        t.setPlaceholder(muted(empty));
        t.setMinHeight(96);
        return t;
    }
    static <T> void col(TableView<T> t,String title,int width,Function<T,?> fn) {
        TableColumn<T,String> col=new TableColumn<>(title);
        col.setCellValueFactory(v -> new ReadOnlyStringWrapper(String.valueOf(fn.apply(v.getValue()))));
        col.setPrefWidth(width);
        col.setMinWidth(Math.min(50,width));
        col.setSortable(false);
        t.getColumns().add(col);
    }
    static String percent(Stats s,int n) { return String.format(Locale.ROOT,"%.1f%%",s.rate(n)); }
    static String decimal(double d) { return String.format(Locale.ROOT,"%.1f",d); }

    static String color(Policy policy) {
        return switch (policy) { case FIFO -> "#285fd5"; case LRU -> "#07846f"; case OPT -> "#8350c9"; };
    }

    static final class Lane {
        final Policy policy;
        final String accent;
        final VBox box;
        final Label current=label("—","mono"), state=muted("等待启动"), faults=label("0","value"), hits=label("0","value"),
                time=label("0","value"), last=muted("暂无访问"), mapping=label("—","tag");
        final HBox slots=row();
        final ScrollPane scroll=new ScrollPane(slots);
        Stats stats = new Stats();
        Step previous, shown;
        Stage stage;
        boolean awaiting;

        Lane(Policy p) {
            policy=p;
            accent=color(p);
            var name=title(p.name());
            name.setStyle("-fx-text-fill:"+accent);
            var metrics=row(new VBox(muted("缺页"),faults),gap(),new VBox(muted("TLB 命中"),hits),gap(),new VBox(muted("累计 ns"),time));
            scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            scroll.setFitToHeight(true);
            scroll.setMinHeight(42);
            scroll.setPrefHeight(42);
            scroll.setMaxHeight(42);
            box=card(row(name,muted(p.label),gap(),state),metrics,scroll,row(current,mapping,gap(),last));
            box.setSpacing(6);
            box.setPrefWidth(1);
            grow(box);
            box.setStyle("-fx-border-width:3 1 1 1; -fx-border-color:"+accent+" #dfe6ef #dfe6ef #dfe6ef;");
            reset(3,true);
        }

        void reset(int n,boolean tlb) {
            stats=new Stats();
            previous=shown=null;
            stage=null;
            awaiting=false;
            slots.getChildren().clear();
            for (int i=0;i<n;i++) slots.getChildren().add(label("F"+i+"   –","frame"));
            current.setText("—");
            mapping.setText("—");
            last.setText("等待访问");
            state.setText("就绪");
            totals(tlb,0);
        }

        private void totals(boolean tlb,long pendingTime) {
            faults.setText(""+stats.faults);
            hits.setText(tlb?""+stats.hits:"—");
            time.setText(""+(stats.total+pendingTime));
        }

        void display(Step s,Stage at,boolean tlb,boolean committed,boolean waiting) {
            shown=s;
            stage=at;
            awaiting=waiting;
            totals(tlb,committed?0:at.elapsed());
            Phase phase=at.phase();
            if (!committed) {
                if (s.fault() && phase.ordinal()>=Phase.TABLE.ordinal()) faults.setText(""+(stats.faults+1));
                if (s.hit() && phase!=Phase.SPLIT) hits.setText(""+(stats.hits+1));
            }
            String[] pages=at.after().frames().split(" ");
            boolean active=phase==Phase.CHOOSE || phase==Phase.UPDATE || phase==Phase.ACCESS;
            for (int i=0;i<pages.length;i++) {
                Label l=(Label)slots.getChildren().get(i);
                l.setText("F"+i+"   "+(pages[i].equals("–")?"–":"P"+pages[i]));
                l.setStyle(active && i==s.frame()?"-fx-background-color:"+accent+"; -fx-text-fill:white;":"");
            }
            if (active && pages.length>3) scroll.setHvalue((double)s.frame()/(pages.length-1));
            current.setText(hex(s.address()));
            boolean known=active || phase==Phase.RETRY || phase==Phase.FILL ||
                    (phase==Phase.TLB && s.hit()) || (phase==Phase.TABLE && !s.fault());
            mapping.setText("P"+s.page()+" → "+(known?"F"+s.frame():"?"));
            mapping.setStyle("-fx-text-fill:"+accent+";");
            String detail=s.fault()?(s.victim()<0?"缺页装入":"换出 P"+s.victim()):tlb?"TLB 命中":"页表命中";
            last.setText(phase==Phase.ACCESS?detail:phase.label);
            last.setTooltip(new Tooltip("第 "+s.number()+" 次访问，已耗时 "+at.elapsed()+" ns"));
        }

        void restore(Config c) {
            if (previous==null) reset(c.frames(),c.tlb());
            else display(previous,previous.stages(c).getLast(),c.tlb(),true,false);
        }
    }
}
