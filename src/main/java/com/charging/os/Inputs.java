package com.charging.os;

import java.nio.file.Files;
import java.util.*;
import java.util.function.Consumer;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import static com.charging.os.Sequences.*;
import static com.charging.os.Simulation.*;
import static com.charging.os.Views.*;

final class Inputs {
    final TextArea text=new TextArea(SAMPLE);
    final TextField frames=new TextField("3"), memory=new TextField("100"), lookup=new TextField("10"),
            interrupt=new TextField("2000"), seed=new TextField("42");
    final CheckBox tlb=new CheckBox("启用 TLB");
    final Label source=muted("指导书示例");
    final VBox panel;
    final Consumer<String> message;
    final ComboBox<String> type=combo(TYPES);
    final TextField length=new TextField("24"), lo=new TextField("0000"), hi=new TextField("3FFF"),
            stride=new TextField("1"), hot=new TextField("1 2 3"), ratio=new TextField("85"),
            cycle=new TextField("1 2 3 4 1 2 5");
    final Label count=muted("");

    Inputs(Consumer<String> message) {
        this.message=message;
        tlb.setSelected(true);
        lookup.disableProperty().bind(tlb.selectedProperty().not());
        text.setWrapText(true);
        text.setPromptText("直接输入十六进制地址，或点击手工输入");
        text.setPrefHeight(133);
        text.setMinHeight(87);
        text.textProperty().addListener((obs,old,value)->source.setText("手动输入"));
        var input=card(row(title("逻辑地址"),gap(),primary("手工输入",this::manualDialog)),
                row(source,gap(),muted("十六进制 · 可编辑")),grow(text),
                row(button("示例",()->set(SAMPLE,"指导书示例")),button("导入",this::importFile),primary("生成序列",this::generateDialog)));
        var grid=new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        field(grid,0,"驻留页框数",frames);
        field(grid,1,"内存 / ns",memory);
        field(grid,2,"快表 / ns",lookup);
        field(grid,3,"缺页 / ns",interrupt);
        panel=new VBox(12,grow(input),card(row(title("实验参数"),gap(),tlb),grid,sourceInfo()));
        panel.getStyleClass().add("inputs");
        panel.setPrefWidth(266);
        panel.setMinWidth(247);
        panel.setMaxWidth(280);
    }
    private Label sourceInfo() {
        count.setText("页框范围 1–64   ·   偏移量 10 位");
        return count;
    }
    static void field(GridPane grid,int i,String name,Control value) {
        grid.addRow(i,new Label(name),value);
        GridPane.setHgrow(value,Priority.ALWAYS);
        value.setMaxWidth(Double.MAX_VALUE);
        if (value instanceof TextField f) f.setPrefColumnCount(8);
    }
    void set(String value,String name) { text.setText(value); source.setText(name); }

    private void manualDialog() {
        var editor=new AddressEditor(panel.getScene().getWindow(),"应用后按四位十六进制显示，保留原顺序和重复地址。")
                .action("替换序列",this::applyManual);
        if (!text.getText().isBlank()) editor.action("追加到末尾",extra->{
            List<Integer> current;
            try { current=parse(text.getText()); }
            catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("原序列有误，"+e.getMessage());
            }
            if (current.size()+extra.size()>LIMIT)
                throw new IllegalArgumentException("追加后超过 "+LIMIT+" 条，请减少输入或替换序列。");
            var combined=new ArrayList<>(current);
            combined.addAll(extra);
            applyManual(combined);
        });
        editor.show();
    }

    private void applyManual(List<Integer> data) {
        set(format(data),"手动输入");
        message.accept("已应用 "+data.size()+" 条逻辑地址，可点击“开始”或“地址单步”。");
    }

    static int number(TextField field,String name,int min,int max) {
        try {
            int v=Integer.parseInt(field.getText().strip());
            if (v>=min && v<=max) return v;
        } catch (NumberFormatException ignored) { }
        throw new IllegalArgumentException(name+"须为 "+min+" 至 "+max+" 的整数");
    }
    private long seedValue() {
        try { return Long.parseLong(seed.getText().strip()); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("种子须为 64 位整数"); }
    }
    Config read(boolean anomaly) {
        return read(anomaly?BELADY:parse(text.getText()),anomaly);
    }
    Config read(List<Integer> addresses,boolean anomaly) {
        return new Config(addresses,anomaly?3:number(frames,"页框数",1,64),
                number(memory,"内存时间",1,999999999),number(lookup,"快表时间",0,999999999),
                number(interrupt,"缺页时间",0,999999999),tlb.isSelected(),source.getText(),seedValue(),List.of(Policy.values()));
    }
    void load(Config c) {
        set(format(c.input()),c.source());
        frames.setText(""+c.frames());
        memory.setText(""+c.memory());
        lookup.setText(""+c.lookup());
        interrupt.setText(""+c.interrupt());
        tlb.setSelected(c.tlb());
        seed.setText(""+c.seed());
    }

    private void importFile() {
        FileChooser dialog=new FileChooser();
        dialog.getExtensionFilters().add(new FileChooser.ExtensionFilter("UTF-8 地址文件","*.txt","*.csv"));
        var file=dialog.showOpenDialog(panel.getScene().getWindow());
        if (file==null) return;
        try {
            if (file.length()>2000000) throw new IllegalArgumentException("文件过大，最多 2 MB");
            var data=parse(Files.readString(file.toPath()));
            set(format(data),"文件导入");
            message.accept("已导入 "+data.size()+" 条逻辑地址");
        } catch (Exception e) { message.accept("导入失败，"+e.getMessage()); }
    }

    private void generateDialog() {
        var dialog=new Dialog<ButtonType>();
        dialog.initOwner(panel.getScene().getWindow());
        dialog.setTitle("生成访问序列");
        var grid=new GridPane();
        grid.setHgap(15);
        grid.setVgap(8);
        grid.setPadding(new Insets(10));
        field(grid,0,"生成策略",type);
        field(grid,1,"地址个数",length);
        field(grid,2,"下界（十六进制）",lo);
        field(grid,3,"上界（十六进制）",hi);
        var draft=new TextField(seed.getText());
        field(grid,4,"随机种子",draft);
        field(grid,5,"顺序步长（页）",stride);
        field(grid,6,"热页集合",hot);
        field(grid,7,"热访问比例 %",ratio);
        field(grid,8,"循环页号列表",cycle);
        var hint=muted("页号使用十进制。顺序访问到达上界后回绕。");
        grid.add(hint,0,9,2,1);
        Runnable enable=()->{
            stride.setDisable(!type.getValue().equals("顺序"));
            hot.setDisable(!type.getValue().equals("局部性"));
            ratio.setDisable(hot.isDisabled());
            cycle.setDisable(!type.getValue().equals("循环"));
        };
        type.setOnAction(e->enable.run());
        enable.run();
        var ok=new ButtonType("生成并预览",ButtonBar.ButtonData.OK_DONE);
        var pane=dialog.getDialogPane();
        pane.setContent(grid);
        pane.getButtonTypes().addAll(ok,new ButtonType("取消",ButtonBar.ButtonData.CANCEL_CLOSE));
        pane.lookupButton(ok).addEventFilter(javafx.event.ActionEvent.ACTION,e->{
            try {
                long value=Long.parseLong(draft.getText().strip());
                var data=generate(type.getValue(),number(length,"长度",1,LIMIT),address(lo.getText()),address(hi.getText()),value,
                    stride.isDisabled()?1:number(stride,"步长",1,64),cycle.isDisabled()?hot.getText():cycle.getText(),
                    ratio.isDisabled()?100:number(ratio,"热访问比例",0,100));
                seed.setText(""+value);
                set(format(data),type.getValue());
                message.accept("已生成 "+data.size()+" 条，种子 "+value+"。可编辑后再启动。");
            } catch (IllegalArgumentException ex) {
                hint.setText(ex instanceof NumberFormatException?"种子须为 64 位整数":ex.getMessage());
                hint.setStyle("-fx-text-fill:#b34124");
                e.consume();
            }
        });
        dialog.showAndWait();
        grid.getChildren().clear();
    }
}
