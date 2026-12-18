/*
 * Ostinato: no-op GPU stand-ins for runMode=headless.
 * Nothing in this file calls SDL or GL. The objects exist so 26.3 construction and the client tick
 * can ask for a texture, a buffer, or a command encoder and get an empty answer.
 */
package baritone.launch.headless;

import baritone.api.headless.HeadlessPolicy;
import com.mojang.renderpearl.api.device.GpuDevice;

/**
 * 26.4 copy. The no-window stub device is not ported to 26.4's rebuilt render device yet, so the
 * no-window run mode refuses to start there; the normal windowed mode is unaffected.
 */
public final class HeadlessDevices {

    private HeadlessDevices() {}

    public static GpuDevice device() {
        throw new IllegalStateException("Ostinato's no-window mode is not ported to Minecraft 26.4 yet; run it with a window");
    }

    /** Same value as {@link HeadlessPolicy#FAKE_WINDOW_HANDLE}. Not an SDL id. */
    public static long windowHandle() {
        return HeadlessPolicy.FAKE_WINDOW_HANDLE;
    }
}
