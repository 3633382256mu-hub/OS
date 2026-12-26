module com.charging.os {
    requires java.sql;
    requires javafx.controls;
    requires javafx.fxml;
    requires org.xerial.sqlitejdbc;


    opens com.charging.os to javafx.fxml;
    exports com.charging.os;
}