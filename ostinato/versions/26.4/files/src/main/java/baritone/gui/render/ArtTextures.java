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
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/**
 * Texture upload and blit for {@link SingularityArt}: the 26.4 copy. 26.4 replaced dynamic textures with
 * texture providers; until that is ported the upload fails, and the theme draws its plain discs instead.
 */
final class ArtTextures {
    private ArtTextures() {}

    static void upload(Identifier id, NativeImage img) {
        img.close();
        throw new UnsupportedOperationException("singularity art textures are not ported to 26.4 yet");
    }

    static void blit(GuiGraphicsExtractor ms, Identifier id, int u, int v, int uw, int vh, int tw, int th, int argb) {
        // never reached: upload() fails first, so the theme draws plain discs
    }
}
