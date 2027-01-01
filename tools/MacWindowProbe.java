import java.awt.EventQueue;
import java.awt.Frame;
import java.awt.GraphicsEnvironment;

public class MacWindowProbe {
    public static void main(String[] args) throws Exception {
        if (GraphicsEnvironment.isHeadless()) throw new IllegalStateException("No display");
        EventQueue.invokeAndWait(() -> {
            Frame frame = new Frame("VIPTV");
            try {
                frame.setSize(640, 360);
                frame.setVisible(true);
                if (!frame.isShowing()) throw new IllegalStateException("No window");
                System.out.println("AWT window opened");
            } finally {
                frame.dispose();
            }
        });
    }
}
