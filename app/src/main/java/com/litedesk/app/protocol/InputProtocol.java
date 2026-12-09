package com.litedesk.app.protocol;

import java.util.List;

import hbb.MessageOuterClass;

/**
 * Exact RustDesk MouseEvent / KeyEvent protocol builders matching src/common.rs
 * and src/server/input_service.rs.
 */
public final class InputProtocol {

    public static final int MOUSE_TYPE_MOVE = 0;
    public static final int MOUSE_TYPE_DOWN = 1;
    public static final int MOUSE_TYPE_UP = 2;
    public static final int MOUSE_TYPE_WHEEL = 3;
    public static final int MOUSE_TYPE_TRACKPAD = 4;
    public static final int MOUSE_TYPE_MOVE_RELATIVE = 5;

    public static final int MOUSE_BUTTON_LEFT = 0x01;
    public static final int MOUSE_BUTTON_RIGHT = 0x02;
    public static final int MOUSE_BUTTON_WHEEL = 0x04;

    private InputProtocol() {
    }

    public static int mouseMask(int button, int type) {
        return (button << 3) | (type & 0x07);
    }

    public static MessageOuterClass.Message buildMouseMove(int x, int y) {
        MessageOuterClass.MouseEvent me = MessageOuterClass.MouseEvent.newBuilder()
                .setMask(MOUSE_TYPE_MOVE)
                .setX(x)
                .setY(y)
                .build();
        return MessageOuterClass.Message.newBuilder().setMouseEvent(me).build();
    }

    public static MessageOuterClass.Message buildMouseButton(
            int button,
            boolean down,
            int x,
            int y,
            List<MessageOuterClass.ControlKey> modifiers
    ) {
        int mask = mouseMask(button, down ? MOUSE_TYPE_DOWN : MOUSE_TYPE_UP);
        MessageOuterClass.MouseEvent.Builder b = MessageOuterClass.MouseEvent.newBuilder()
                .setMask(mask)
                .setX(x)
                .setY(y);
        if (modifiers != null && !modifiers.isEmpty()) {
            b.addAllModifiers(modifiers);
        }
        return MessageOuterClass.Message.newBuilder().setMouseEvent(b.build()).build();
    }

    public static MessageOuterClass.Message buildMouseWheel(int dx, int dy) {
        return buildMouseWheel(dx, dy, null);
    }

    public static MessageOuterClass.Message buildMouseWheel(
            int dx,
            int dy,
            List<MessageOuterClass.ControlKey> modifiers
    ) {
        MessageOuterClass.MouseEvent.Builder b = MessageOuterClass.MouseEvent.newBuilder()
                .setMask(MOUSE_TYPE_WHEEL)
                .setX(dx)
                .setY(dy);
        if (modifiers != null && !modifiers.isEmpty()) {
            b.addAllModifiers(modifiers);
        }
        return MessageOuterClass.Message.newBuilder().setMouseEvent(b.build()).build();
    }

    public static MessageOuterClass.Message buildTextSeq(String seq) {
        MessageOuterClass.KeyEvent ke = MessageOuterClass.KeyEvent.newBuilder()
                .setMode(MessageOuterClass.KeyboardMode.Legacy)
                .setPress(true)
                .setSeq(seq)
                .build();
        return MessageOuterClass.Message.newBuilder().setKeyEvent(ke).build();
    }

    public static MessageOuterClass.Message buildCharKey(
            int charCode,
            boolean down,
            List<MessageOuterClass.ControlKey> modifiers
    ) {
        MessageOuterClass.KeyEvent.Builder b = MessageOuterClass.KeyEvent.newBuilder()
                .setMode(MessageOuterClass.KeyboardMode.Legacy)
                .setDown(down)
                .setChr(charCode);
        if (modifiers != null && !modifiers.isEmpty()) {
            b.addAllModifiers(modifiers);
        }
        return MessageOuterClass.Message.newBuilder().setKeyEvent(b.build()).build();
    }

    public static MessageOuterClass.Message buildControlKey(
            MessageOuterClass.ControlKey key,
            boolean down,
            List<MessageOuterClass.ControlKey> modifiers
    ) {
        MessageOuterClass.KeyEvent.Builder b = MessageOuterClass.KeyEvent.newBuilder()
                .setMode(MessageOuterClass.KeyboardMode.Legacy)
                .setDown(down)
                .setControlKey(key);
        if (modifiers != null && !modifiers.isEmpty()) {
            b.addAllModifiers(modifiers);
        }
        return MessageOuterClass.Message.newBuilder().setKeyEvent(b.build()).build();
    }

    /**
     * Maps SurfaceView touch coordinates (0..viewW, 0..viewH) into remote desktop coordinates
     * offset by the active display origin (displayX, displayY).
     */
    public static int[] mapSurfaceToRemote(
            float touchX, float touchY,
            int viewW, int viewH,
            int displayX, int displayY,
            int remoteW, int remoteH
    ) {
        if (viewW <= 0 || viewH <= 0 || remoteW <= 0 || remoteH <= 0) {
            return new int[]{displayX, displayY};
        }
        float nx = Math.max(0f, Math.min(1f, touchX / (float) viewW));
        float ny = Math.max(0f, Math.min(1f, touchY / (float) viewH));
        int rx = Math.min(remoteW - 1, Math.max(0, Math.round(nx * (remoteW - 1))));
        int ry = Math.min(remoteH - 1, Math.max(0, Math.round(ny * (remoteH - 1))));
        return new int[]{displayX + rx, displayY + ry};
    }

    /**
     * Maps remote desktop coordinates (virtual screen space) back to SurfaceView pixels
     * (0..viewW, 0..viewH). Returns null when the pointer is outside the currently viewed display.
     */
    public static float[] mapRemoteToSurface(
            int remoteX, int remoteY,
            int viewW, int viewH,
            int displayX, int displayY,
            int remoteW, int remoteH
    ) {
        if (viewW <= 0 || viewH <= 0 || remoteW <= 1 || remoteH <= 1) {
            return null;
        }
        int localX = remoteX - displayX;
        int localY = remoteY - displayY;
        if (localX < 0 || localY < 0 || localX >= remoteW || localY >= remoteH) {
            return null;
        }
        float sx = ((float) localX / (float) (remoteW - 1)) * (float) viewW;
        float sy = ((float) localY / (float) (remoteH - 1)) * (float) viewH;
        return new float[]{sx, sy};
    }
}
