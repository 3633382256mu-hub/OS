package com.charging.os;

import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.scene.*;
import javafx.stage.*;

public class HelloApplication extends Application {
    private HelloController controller;
    @Override public void start(Stage stage) throws Exception {
        var loader=new FXMLLoader(getClass().getResource("hello-view.fxml"));
        Parent root=loader.load();
        controller=loader.getController();
        var bounds=Screen.getPrimary().getVisualBounds();
        var scene=new Scene(root,Math.min(1370,bounds.getWidth()-20),Math.min(850,bounds.getHeight()-55));
        scene.getStylesheets().add(getClass().getResource("style.css").toExternalForm());
        stage.setTitle("分页管理系统  ·  积极向上学好OS");
        stage.setMinWidth(1050);
        stage.setMinHeight(655);
        stage.setScene(scene);
        stage.show();
    }
    @Override public void stop() { if (controller!=null) controller.close(); }
}
