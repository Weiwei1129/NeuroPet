package com.group_finity.mascot.neuro;

import com.group_finity.mascot.Mascot;
import com.group_finity.mascot.NativeFactory;
import com.group_finity.mascot.wayland.WaylandDesktop;
import com.group_finity.mascot.image.TranslucentWindow;
import com.group_finity.mascot.win.SmoothWindow;
import java.awt.Component;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;

/** Click-through animation frames positioned in desktop coordinates. */
final class SpriteEffect implements AutoCloseable {
    private final TranslucentWindow window;
    private final SmoothWindow smooth;

    SpriteEffect(boolean behind) {
        if (Bubble.mockUnseen || !Desktop.WIN && !WaylandDesktop.enabled()) {
            window = null;
            smooth = null;
            return;
        }
        window = NativeFactory.getInstance().newTransparentWindow();
        smooth = SmoothWindow.of(window);
        if (smooth != null) smooth.ghost();
        if (WaylandDesktop.enabled()) {
            window.setClickThrough();
            if (behind) WaylandDesktop.placeBehind(window.asComponent());
        }
        window.setAlwaysOnTop(true);
    }

    boolean available() { return window != null && (smooth != null || WaylandDesktop.enabled()); }

    void show(BufferedImage image, int x, int y) {
        if (smooth != null) {
            show(((DataBufferInt) image.getRaster().getDataBuffer()).getData(),
                    image.getWidth(), image.getHeight(), x, y, 255);
        } else if (available()) {
            window.setImage(NativeFactory.getInstance().newNativeImage(image));
            present(image.getWidth(), image.getHeight(), x, y, 255);
        }
    }

    void show(int[] pixels, int width, int height, int x, int y, int opacity) {
        if (smooth != null) {
            smooth.present(pixels, width, height, x, y, opacity);
            Component component = window.asComponent();
            if (!component.isVisible()) {
                component.setBounds(x + SmoothWindow.shift, y, width, height);
                component.setVisible(true);
                smooth.present(pixels, width, height, x, y, opacity);
            }
        } else if (available()) {
            if (pixels != null) {
                BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE);
                int[] target = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
                System.arraycopy(pixels, 0, target, 0, width * height);
                window.setImage(NativeFactory.getInstance().newNativeImage(image));
            }
            present(width, height, x, y, opacity);
        }
    }

    private void present(int width, int height, int x, int y, int opacity) {
        Component component = window.asComponent();
        WaylandDesktop.setOpacity(component, opacity);
        component.setBounds(x, y, width, height);
        if (component.isVisible()) window.updateImage();
        else component.setVisible(true);
    }

    void hide() {
        if (window != null) window.asComponent().setVisible(false);
    }

    void behind(Mascot mascot) {
        if (smooth != null) Songs.behind(smooth.handle(), mascot);
    }

    @Override public void close() {
        if (smooth != null) smooth.close();
        if (window != null) window.dispose();
    }
}
