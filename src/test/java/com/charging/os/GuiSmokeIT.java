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
        fx(()->{
            var image=root.snapshot(null,null);
            var buffer=new BufferedImage((int)image.getWidth(),(int)image.getHeight(),BufferedImage.TYPE_INT_ARGB);
            for(int y=0;y<buffer.getHeight();y++) for(int x=0;x<buffer.getWidth();x++)
                buffer.setRGB(x,y,image.getPixelReader().getArgb(x,y));
            try { ImageIO.write(buffer,"png",Path.of("target",file+".png").toFile()); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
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
