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

    static final class Lane {
        final Policy policy;
        final String accent;
        final VBox box;
        final Label state=muted("等待启动"), faults=label("0","value"), hits=label("0","value"),
                time=label("0","value"), last=muted("暂无访问"), mapping=label("—","tag");
        final HBox slots=row();
        final ScrollPane scroll=new ScrollPane(slots);
        Stats stats = new Stats();
        Step previous;

        Lane(Policy p) {
            policy=p;
            accent=switch (p) { case FIFO -> "#285fd5"; case LRU -> "#07846f"; case OPT -> "#8350c9"; };
            var name=title(p.name());
            name.setStyle("-fx-text-fill:"+accent);
            var metrics=row(new VBox(muted("缺页"),faults),gap(),new VBox(muted("TLB 命中"),hits),gap(),new VBox(muted("累计 ns"),time));
            scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            scroll.setFitToHeight(true);
            scroll.setMinHeight(42);
            scroll.setPrefHeight(42);
            scroll.setMaxHeight(42);
            box=card(row(name,muted(p.label),gap(),state),metrics,scroll,row(mapping,gap(),last));
            box.setSpacing(6);
            box.setPrefWidth(1);
            grow(box);
            box.setStyle("-fx-border-width:3 1 1 1; -fx-border-color:"+accent+" #dfe6ef #dfe6ef #dfe6ef;");
            reset(3,true);
        }

        void reset(int n,boolean tlb) {
            stats=new Stats();
            previous=null;
            slots.getChildren().clear();
            for (int i=0;i<n;i++) slots.getChildren().add(label("F"+i+"   –","frame"));
            update(null,tlb);
        }

        void update(Step s,boolean tlb) {
            faults.setText(""+stats.faults);
            hits.setText(tlb?""+stats.hits:"—");
            time.setText(""+stats.total);
            if (s==null) {
                mapping.setText("—");
                last.setText("等待访问");
                state.setText("就绪");
                return;
            }
            String[] pages=s.snapshot().split(" ");
            for (int i=0;i<pages.length;i++) {
                Label l=(Label)slots.getChildren().get(i);
                l.setText("F"+i+"   "+(pages[i].equals("–")?"–":"P"+pages[i]));
                l.setStyle(i==s.frame()?"-fx-background-color:"+accent+"; -fx-text-fill:white;":"");
            }
            if (pages.length>3) scroll.setHvalue((double)s.frame()/(pages.length-1));
            mapping.setText(s.mapping());
            mapping.setStyle("-fx-text-fill:"+accent+";");
            last.setText((s.fault()?(s.victim()<0?"缺页装入":"换出 P"+s.victim()):tlb?"TLB "+s.status(true):"页表命中")+"   +"+s.elapsed()+" ns");
        }
    }
}
