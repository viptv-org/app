import java.awt.Window;
import java.util.Arrays;
import org.viptv.app.MainKt;

public class WindowTrace {
    public static void main(String[] args) {
        new Thread(() -> {
            for (int i = 0; i < 75; i++) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    break;
                }
                if (i >= 10 && Arrays.stream(Window.getWindows()).anyMatch(Window::isShowing)) System.exit(0);
            }
            System.err.println("VIPTV did not open a window");
            System.exit(2);
        }).start();
        MainKt.main();
    }
}
