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

package baritone.utils.compat;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.RenderPass;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.FrostedIceBlock;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;

/**
 * Game calls that differ between Minecraft versions. This is the 26.3 copy; versions/26.4 overlays its own.
 * Keep the two copies' method lists the same, so shared code compiles against either.
 */
public final class GameCompat {
    private GameCompat() {}

    /** A falling (vertical) flow of water or lava. */
    public static boolean isFalling(FluidState fs) {
        return fs.getValueOrElse(FlowingFluid.FALLING, false);
    }

    /** Water or lava, still or flowing (any fluid that can fall). */
    public static boolean hasFalling(FluidState fs) {
        return fs.hasProperty(FlowingFluid.FALLING);
    }

    public static boolean isFlowingWater(FluidState fs) {
        return fs.getType() == Fluids.FLOWING_WATER;
    }

    public static boolean isWater(Fluid f) {
        return f == Fluids.WATER || f == Fluids.FLOWING_WATER;
    }

    public static boolean isLava(Fluid f) {
        return f == Fluids.LAVA || f == Fluids.FLOWING_LAVA;
    }

    public static BlockState frostedIceMeltsInto() {
        return FrostedIceBlock.meltsInto();
    }

    public static KeyEvent keyEvent(int key, int scancode, int modifiers) {
        return new KeyEvent(key, scancode, modifiers);
    }

    /** Cursor position in window pixels. */
    public static double mouseX(Minecraft mc) {
        return mc.mouseHandler.xpos();
    }

    public static double mouseY(Minecraft mc) {
        return mc.mouseHandler.ypos();
    }

    /** The server's command tree, or null when this version doesn't expose it. */
    public static com.mojang.brigadier.CommandDispatcher<?> commands(ClientPacketListener c) {
        return c.getCommands();
    }

    /** Whether the explosion pushed this player. */
    public static boolean explosionPushedUs(ClientboundExplodePacket p) {
        return p.playerKnockback().isPresent();
    }

    /** Undead and the like: poison and regeneration do nothing to them. */
    public static boolean ignoresPoisonAndRegen(LivingEntity e) {
        return e.typeHolder().is(EntityTypeTags.IGNORES_POISON_AND_REGEN);
    }

    public static boolean canPlaceWater(LiquidBlockContainer c, LivingEntity e, BlockGetter level, BlockPos pos, BlockState s) {
        return c.canPlaceLiquid(e, level, pos, s, Fluids.WATER);
    }

    /** What LivingEntity.jumpInLiquid takes on this version. */
    public static TagKey<Fluid> liquid(TagKey<Fluid> tag) {
        return tag;
    }

    public static RandomState randomState(HolderLookup.RegistryLookup<NormalNoise> noises, long seed, NoiseGeneratorSettings settings) {
        return RandomState.create(noises, seed, settings);
    }

    public static boolean solidLayerUsesBlockFormat() {
        return ChunkSectionLayer.SOLID.vertexFormat() == DefaultVertexFormat.BLOCK;
    }

    public static RenderPass openPass(Supplier<String> label, RenderTarget target) {
        return RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                label, target.getColorTextureView(), Optional.empty(), target.getDepthTextureView(), OptionalDouble.empty());
    }

    /** What RenderSetup.builder takes on this version. */
    public static com.mojang.renderpearl.api.pipeline.RenderPipeline forSetup(com.mojang.renderpearl.api.pipeline.RenderPipeline p) {
        return p;
    }

    /** The vanilla pipeline registry, seen through Baritone's mixin accessor. */
    public static baritone.utils.accessor.IRenderPipelines pipelines() {
        return (baritone.utils.accessor.IRenderPipelines) new RenderPipelines();
    }

    /** Mouse and partial tick for the newer one-argument screen render call; unused on this version. */
    public static int guiMouseX(GuiGraphicsExtractor g) {
        return 0;
    }

    public static int guiMouseY(GuiGraphicsExtractor g) {
        return 0;
    }

    public static float guiPartialTicks(GuiGraphicsExtractor g) {
        return 0f;
    }
}
