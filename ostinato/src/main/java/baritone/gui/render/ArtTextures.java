/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 */

package baritone.gui.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

/**
 * Texture upload and blit for {@link SingularityArt}, which differ between Minecraft versions.
 * This is the 26.3 copy; versions/26.4 overlays its own.
 */
final class ArtTextures {
    private ArtTextures() {}

    static void upload(Identifier id, NativeImage img) {
        Minecraft.getInstance().getTextureManager().register(id, new LinearTexture(id.toString(), img));
    }

    static void blit(GuiGraphicsExtractor ms, Identifier id, int u, int v, int uw, int vh, int tw, int th, int argb) {
        ms.blit(RenderPipelines.GUI_TEXTURED, id, 0, 0, u, v, uw, vh, tw, th, argb);
    }

    /** DynamicTexture that samples linearly, so the pictures stay smooth when scaled up. */
    private static final class LinearTexture extends DynamicTexture {
        LinearTexture(String label, NativeImage img) {
            super(() -> label, img);
            this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        }
    }
}
