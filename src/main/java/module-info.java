module com.charging.os {
    requires javafx.controls;
    requires javafx.fxml;


    opens com.charging.os to javafx.fxml;
    exports com.charging.os;
}