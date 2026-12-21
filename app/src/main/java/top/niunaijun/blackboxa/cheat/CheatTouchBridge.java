package top.niunaijun.blackboxa.cheat;

/**
 * JNI bridge to libcheat.so (loaded by BlackBoxLoader in the Standoff 2 virtual client process).
 * Do NOT load the library here: it is already loaded by the host loader before Application.onCreate.
 */
public final class CheatTouchBridge {

    private CheatTouchBridge() {
    }

    /**
     * action: 99 = show ImGui menu, 98 = hide ImGui menu,
     *         0 = DOWN, 1 = UP, 2 = MOVE, 5 = POINTER_DOWN, 6 = POINTER_UP.
     * x/y are raw screen/window coordinates, pointerId is the MotionEvent pointer id.
     */
    public static native boolean nativeTouch(int action, float x, float y, int pointerId);
}
