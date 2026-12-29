package com.charging.os;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.stage.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** 显式运行 mvnw.cmd -Dtest=GuiSmokeIT test，需要图形桌面。 */
class GuiSmokeIT {
    private Parent root;
    private HelloController controller;
    private Stage window;

    private void fx(Runnable action) throws Exception {
        var task=new FutureTask<Void>(action,null);
        Platform.runLater(task);
        task.get(10,TimeUnit.SECONDS);
    }

    private Button button(String text) {
        return root.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b->text.equals(b.getText())).findFirst().orElseThrow(()->new AssertionError(text));
    }

    private boolean label(String text) {
        return root.lookupAll(".label").stream().anyMatch(n->n instanceof Label l && l.getText()!=null && l.getText().contains(text));
    }

    private void click(String text) throws Exception {
        fx(()->{
            var b=button(text);
            assertFalse(b.isDisabled(),text);
            b.fire();
            root.applyCss();
            root.layout();
        });
    }

    private void await(BooleanSupplier ready) throws Exception {
        for (int i=0;i<200;i++) {
            var check=new FutureTask<>(ready::getAsBoolean);
            Platform.runLater(check);
            if (check.get(5,TimeUnit.SECONDS)) return;
            Thread.sleep(50);
        }
        fx(()->fail("界面等待超时，"+((Label)root.lookup("#notice")).getText()));
    }

    private void capture(String file) throws Exception {
        fx(()->capture(root,file));
    }

    private void enterAddresses(String entry,String submit,String text,boolean decimal) throws Exception {
        fx(()->Platform.runLater(()->button(entry).fire()));
        await(()->Window.getWindows().stream().anyMatch(w->w.getScene().lookup("#addressDraft")!=null));
        fx(()->{
            var dialog=Window.getWindows().stream().filter(w->w.getScene().lookup("#addressDraft")!=null)
                    .findFirst().orElseThrow();
            var pane=(DialogPane)dialog.getScene().getRoot();
            var draft=(TextArea)pane.lookup("#addressDraft");
            var apply=(Button)pane.lookupButton(pane.getButtonTypes().stream()
                    .filter(type->submit.equals(type.getText())).findFirst().orElseThrow());
            if (!submit.equals("取消")) {
                assertTrue(apply.isDisabled());
                draft.setText("0000H\n1 GG");
                assertTrue(apply.isDisabled());
                assertTrue(((Label)pane.lookup("#addressStatus")).getText().contains("第 2 行第 2 项"));
            }
            if (decimal) ((ComboBox<?>)pane.lookup("#addressRadix")).getSelectionModel().selectLast();
            draft.setText(text);
            assertFalse(apply.isDisabled());
            assertFalse(((TableView<?>)pane.lookup(".table-view")).getItems().isEmpty());
            if (decimal) capture(pane,"manual-addresses");
            apply.fire();
        });
        await(()->Window.getWindows().size()==1);
    }

    private void capture(Parent surface,String file) {
        var image=surface.snapshot(null,null);
        var buffer=new BufferedImage((int)image.getWidth(),(int)image.getHeight(),BufferedImage.TYPE_INT_ARGB);
        for(int y=0;y<buffer.getHeight();y++) for(int x=0;x<buffer.getWidth();x++)
            buffer.setRGB(x,y,image.getPixelReader().getArgb(x,y));
        try { ImageIO.write(buffer,"png",Path.of("target",file+".png").toFile()); }
        catch (Exception e) { throw new RuntimeException(e); }
    }

    @Test @Timeout(90) void playbackAndBatch(@TempDir Path dir) throws Exception {
        String prior=System.getProperty("pager.home");
        System.setProperty("pager.home",dir.toString());
        Platform.startup(()->Platform.setImplicitExit(false));
        try {
            fx(()->{
                var loader=new FXMLLoader(HelloApplication.class.getResource("hello-view.fxml"));
                try { root=loader.load(); } catch (Exception e) { throw new RuntimeException(e); }
                controller=loader.getController();
                var scene=new Scene(root,1280,760);
                scene.getStylesheets().add(HelloApplication.class.getResource("style.css").toExternalForm());
                window=new Stage();
                window.setScene(scene);
                window.setX(-10000);
                window.show();
            });
            enterAddresses("手工输入","替换序列","1023，1024\n65535",true);
            fx(()->assertEquals("03FFH 0400H FFFFH",((TextArea)root.lookup(".text-area")).getText()));
            enterAddresses("手工输入","追加到末尾","0x400",false);
            enterAddresses("手工输入","取消","0000",false);
            fx(()->assertEquals("03FFH 0400H FFFFH 0400H",((TextArea)root.lookup(".text-area")).getText()));
            click("阶段微步");
            await(()->label("偏移 1023"));
            fx(()->assertTrue(button("手工输入").isDisabled()));
            click("重置");
            click("示例");
            click("多进程");
            enterAddresses("手工地址","应用到 P2","0xFFFF 0000",false);
            click("单拍");
            click("单拍");
            await(()->label("P2 · FFFFH · 页 63 缺页"));
            enterAddresses("手工地址","新建进程","0400H",false);
            click("单拍");
            await(()->label("P3 · 0400H · 页 1 缺页"));
            click("重置实验");
            click("单拍");
            await(()->label("P1 · 页 0 缺页"));
            click("添加进程");
            click("挂起所选");
            click("恢复所选");
            fx(()->((ComboBox<?>)root.lookup("#labSpeed")).getSelectionModel().selectLast());
            click("一键演示");
            await(()->label("检测到抖动    4 / 4") && !label("未检测到抖动    4 / 4"));
            click("暂停实验");
            capture("lab-pressure");
            click("继续实验");
            await(()->label("控制前后每 100 拍平均完成"));
            capture("lab-recovered");
            click("保存实验");
            await(()->label("已保存 4500 拍"));
            click("手动接管");
            click("恢复所选");
            click("实验记录");
            await(()->Window.getWindows().size()==2);
            fx(()->{
                var dialog=Window.getWindows().stream().filter(w->w!=window).findFirst().orElseThrow();
                var pane=(DialogPane)dialog.getScene().getRoot();
                ((Button)pane.lookupButton(ButtonType.OK)).fire();
            });
            await(()->label("正在按原时钟回放"));
            click("暂停实验");
            fx(()->Platform.runLater(()->button("对照实验").fire()));
            await(()->Window.getWindows().size()==2);
            fx(()->{
                var dialog=Window.getWindows().stream().filter(w->w!=window).findFirst().orElseThrow();
                var content=dialog.getScene().getRoot();
                var comparisons=(TableView<?>)content.lookup(".table-view");
                assertEquals(12,comparisons.getItems().size());
                comparisons.getSelectionModel().select(4);
                capture(content,"lab-compare");
                content.lookupAll(".button").stream().filter(n->n instanceof Button b && "回放所选".equals(b.getText()))
                        .map(Button.class::cast).findFirst().orElseThrow().fire();
            });
            await(()->label("正在按原时钟回放"));
            click("重置实验");
            fx(()->{ window.setWidth(1050); window.setHeight(655); });
            await(()->root.getLayoutBounds().getWidth()<1100);
            capture("lab-small");
            fx(()->assertTrue(root.lookupAll(".load-chart .chart-series-line").stream()
                    .filter(javafx.scene.shape.Path.class::isInstance).map(javafx.scene.shape.Path.class::cast)
                    .allMatch(line->line.getElements().isEmpty())));
            fx(()->{ window.setWidth(1280); window.setHeight(760); });
            await(()->root.getLayoutBounds().getWidth()>1200);
            click("模拟器");
            click("阶段微步");
            await(()->label("偏移 650"));
            click("页表与 TLB");
            await(()->Window.getWindows().size()==2);
            for(int i=0;i<5;i++) click("阶段微步");
            await(()->label("无效 → F0"));
            capture("stage");
            click("地址单步");
            await(()->label("已暂停   1 / 8"));
            fx(()->assertTrue(label("028AH")));
            click("继续");
            click("暂停");
            click("继续");
            fx(()->root.lookupAll(".check-box").stream().filter(n->n instanceof CheckBox b && b.getText().equals("跳过动画"))
                    .forEach(n->((CheckBox)n).fire()));
            await(()->label("已保存 24"));
            capture("complete");
            click("性能分析");
            capture("analysis");
            click("批量实验");
            click("运行批量实验");
            await(()->label("15 条算法结果"));
            capture("batch");
            click("历史记录");
            await(()->label("均匀随机"));
            capture("history");
            fx(()->{
                var records=root.lookupAll(".table-view").stream().map(n->(TableView<?>)n)
                        .filter(t->t.getItems().size()==6).findFirst().orElseThrow();
                records.getSelectionModel().select(0);
            });
            click("查看整批");
            await(()->!button("运行批量实验").isDisabled());
            click("历史记录");
            await(()->label("均匀随机"));
            fx(()->root.lookupAll(".table-view").stream().map(n->(TableView<?>)n)
                    .filter(t->t.getItems().size()==6).findFirst().orElseThrow().getSelectionModel().selectLast());
            click("回放记录");
            await(()->label("回放结束"));
            click("重置");
            fx(()->((TextArea)root.lookup(".text-area")).setText(Sequences.format(
                    Sequences.generate("均匀随机",30000,0,65535,42,1,"",0))));
            click("开始");
            await(()->label("已保存 90000"));
        } finally {
            fx(()->{ if (controller!=null) controller.close(); if (window!=null) window.close(); });
            Platform.exit();
            if (prior==null) System.clearProperty("pager.home"); else System.setProperty("pager.home",prior);
        }
    }
}
