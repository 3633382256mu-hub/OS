package com.charging.os;

import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import static com.charging.os.Sequences.*;
import static com.charging.os.Views.*;

/** 手工输入的草稿与当前实验隔离，确认后才提交已经校验的 16 位地址。 */
final class AddressEditor {
    private final Dialog<ButtonType> dialog=new Dialog<>();
    private final DialogPane pane=dialog.getDialogPane();
    private final TextArea draft=new TextArea();
    private final ComboBox<Radix> radix=combo(List.of(Radix.values()));
    private final Label hint=muted(""), status=new Label();
    private record Entry(int index,int address) {}
    private final TableView<Entry> preview=table("输入后可核对页号与页内偏移");
    private List<Integer> data=List.of();

    AddressEditor(Window owner,String description) {
        dialog.initOwner(owner);
        dialog.setTitle("手工输入逻辑地址");
        pane.getStylesheets().addAll(owner.getScene().getStylesheets());
        draft.setId("addressDraft");
        draft.setWrapText(true);
        draft.setPrefRowCount(4);
        radix.setId("addressRadix");
        col(preview,"序号",70,Entry::index);
        col(preview,"十六进制地址",130,e->hex(e.address()));
        col(preview,"十进制地址",120,Entry::address);
        col(preview,"页号",80,e->e.address()>>10);
        col(preview,"页内偏移",110,e->e.address()&1023);
        preview.setPrefHeight(182);
        preview.setFixedCellSize(29);
        status.setWrapText(true);
        status.setId("addressStatus");
        var box=new VBox(9,row(title("逻辑地址序列"),gap(),radix,button("清空",draft::clear)),
                hint,draft,status,grow(preview),muted(description));
        box.setPrefWidth(550);
        pane.setContent(box);
        draft.textProperty().addListener((o,old,value)->validate());
        radix.setOnAction(e->validate());
        dialog.setOnShown(e->Platform.runLater(draft::requestFocus));
    }

    AddressEditor action(String label,Consumer<List<Integer>> apply) {
        var type=new ButtonType(label,pane.getButtonTypes().isEmpty()
                ? ButtonBar.ButtonData.OK_DONE : ButtonBar.ButtonData.OTHER);
        pane.getButtonTypes().add(type);
        pane.lookupButton(type).addEventFilter(ActionEvent.ACTION,e->{
            try { apply.accept(data); }
            catch (IllegalArgumentException ex) {
                error(ex.getMessage());
                e.consume();
            }
        });
        return this;
    }

    void show() {
        pane.getButtonTypes().add(new ButtonType("取消",ButtonBar.ButtonData.CANCEL_CLOSE));
        validate();
        dialog.showAndWait();
    }

    private void error(String text) {
        status.setText(text);
        status.setStyle("-fx-text-fill:#b34124");
    }

    private void validate() {
        boolean hex=radix.getValue()==Radix.HEX;
        hint.setText((hex?"0000H 至 FFFFH，纯数字也按十六进制读取":"0 至 65535，按十进制读取")
                +"。用空格、逗号、分号或换行分隔。");
        draft.setPromptText(hex?"例如 0E8AH  0x0400  03FF  FFFFH":"例如 3722  1024  1023  65535");
        status.setStyle("");
        preview.getItems().clear();
        data=List.of();
        if (draft.getText().isBlank()) status.setText("可输入单个地址或粘贴序列，最多 "+LIMIT+" 条。");
        else try {
            data=parse(draft.getText(),radix.getValue());
            preview.getItems().setAll(IntStream.range(0,data.size()).mapToObj(i->new Entry(i+1,data.get(i))).toList());
            long pages=data.stream().map(a->a>>10).distinct().count();
            status.setText("共 "+data.size()+" 条地址，涉及 "+pages+" 个页面。每页 1 KB。");
        } catch (IllegalArgumentException e) { error(e.getMessage()); }
        for (var type:pane.getButtonTypes())
            if (!type.getButtonData().isCancelButton()) pane.lookupButton(type).setDisable(data.isEmpty());
    }
}
