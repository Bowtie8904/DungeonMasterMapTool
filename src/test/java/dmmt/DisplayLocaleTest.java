package dmmt;

import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import org.junit.jupiter.api.Test;

import dmmt.app.FxTestSupport;
import java.util.Locale;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DisplayLocaleTest {

    @Test
    void configuresEnglishDisplayLocaleBeforeJavaFxLaunch() {
        Locale original = Locale.getDefault();
        Locale originalDisplay = Locale.getDefault(Locale.Category.DISPLAY);
        Locale originalFormat = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.GERMANY);
            Locale.setDefault(Locale.Category.FORMAT, Locale.FRANCE);

            DungeonMasterMapToolLauncher.configureDisplayLocale();

            assertEquals(Locale.ENGLISH, Locale.getDefault());
            assertEquals(Locale.ENGLISH, Locale.getDefault(Locale.Category.DISPLAY));
            assertEquals(Locale.FRANCE, Locale.getDefault(Locale.Category.FORMAT));
            assertEquals("Cancel", ButtonType.CANCEL.getText());
            assertEquals("OK", ButtonType.OK.getText());
            assertEquals("Yes", ButtonType.YES.getText());
            assertEquals("No", ButtonType.NO.getText());
            assertEquals("Close", ButtonType.CLOSE.getText());
        } finally {
            Locale.setDefault(original);
            Locale.setDefault(Locale.Category.DISPLAY, originalDisplay);
            Locale.setDefault(Locale.Category.FORMAT, originalFormat);
        }
    }

    @Test
    void javaFxTestStartupUsesEnglishForActualDialogButtons() throws Exception {
        Locale original = Locale.getDefault();
        Locale originalDisplay = Locale.getDefault(Locale.Category.DISPLAY);
        Locale originalFormat = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.GERMANY);
            FxTestSupport.startJavaFx();
            FutureTask<Void> check = new FutureTask<>(() -> {
                DialogPane pane = new DialogPane();
                pane.getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
                assertEquals("OK", ((Button) pane.lookupButton(ButtonType.OK)).getText());
                assertEquals("Cancel", ((Button) pane.lookupButton(ButtonType.CANCEL)).getText());
                return null;
            });
            Platform.runLater(check);
            check.get(10, TimeUnit.SECONDS);
        } finally {
            Locale.setDefault(original);
            Locale.setDefault(Locale.Category.DISPLAY, originalDisplay);
            Locale.setDefault(Locale.Category.FORMAT, originalFormat);
        }
    }
}
