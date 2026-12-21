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

package baritone.launch.mixins;

import baritone.utils.accessor.IRenderPipelines;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

// 26.4 copy. 26.4 dropped RenderPipelines.LINES_SNIPPET and RenderPipelines.register(RenderPipeline):
// line pipelines are now built on demand by RenderPipelines.lines(...) and nothing is registered up front.
// Shadowing either missing name crashed the game when RenderPipelines loaded, so this copy only shadows
// MATRICES_FOG_SNIPPET (still there) and builds the lines snippet the same way 26.4's own lines pipeline does.
@Mixin(RenderPipelines.class)
public class MixinRenderPipelines implements IRenderPipelines {
    @Final @Shadow
    private static RenderPipeline.Snippet MATRICES_FOG_SNIPPET;

    public RenderPipeline.Snippet getLinesSnippet() {
        return RenderPipeline.builder(MATRICES_FOG_SNIPPET)
            .withVertexShader("core/rendertype_lines")
            .withFragmentShader("core/rendertype_lines")
            .withCull(false)
            .withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR_NORMAL_LINE_WIDTH)
            .withPrimitiveTopology(PrimitiveTopology.LINES)
            .buildSnippet();
    }

    @Override
    public RenderPipeline.Snippet getMatricesFogSnippet() {
        return MATRICES_FOG_SNIPPET;
    }

    @Override
    public RenderPipeline baritone$registerPipeline(final RenderPipeline pipeline) {
        // 26.4 has no pipeline registry; pipelines compile when first used.
        return pipeline;
    }
}
