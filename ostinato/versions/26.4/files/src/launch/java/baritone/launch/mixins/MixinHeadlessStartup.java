/*
 * Ostinato: when this process was created headless, do not load a graphics library or create a GPU device.
 * A stub device is returned so WindowInitFailed is not thrown. Hidden and normal call the real backend.
 */
package baritone.launch.mixins;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;

/**
 * 26.4 copy: empty. The no-window mode is left out on 26.4 (its device stub isn't written yet), and 26.4's
 * startup no longer has the Vulkan probe the 26.3 copy redirects, so a redirect here would stop the game from
 * starting. Windowed play is unaffected.
 */
@Mixin(Minecraft.class)
public class MixinHeadlessStartup {
}
