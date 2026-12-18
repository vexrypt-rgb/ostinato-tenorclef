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
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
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

import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;

/**
 * Game calls that differ between Minecraft versions. This is the 26.4 copy; the shared tree holds the 26.3 one.
 * Keep the two copies' method lists the same, so shared code compiles against either.
 */
public final class GameCompat {
    private GameCompat() {}

    /** A falling (vertical) flow of water or lava. */
    public static boolean isFalling(FluidState fs) {
        return fs.isFalling();
    }

    /** Water or lava, still or flowing (any fluid that can fall). */
    public static boolean hasFalling(FluidState fs) {
        return fs.getType() instanceof FlowingFluid;
    }

    public static boolean isFlowingWater(FluidState fs) {
        return fs.getType() == Fluids.WATER && !fs.isSource();
    }

    public static boolean isWater(Fluid f) {
        return f == Fluids.WATER;
    }

    public static boolean isLava(Fluid f) {
        return f == Fluids.LAVA;
    }

    public static BlockState frostedIceMeltsInto() {
        return ((FrostedIceBlock) Blocks.FROSTED_ICE).meltsInto();
    }

    public static KeyEvent keyEvent(int key, int scancode, int modifiers) {
        return new KeyEvent(key, scancode, modifiers, false);
    }

    /** Cursor position in window pixels. */
    public static double mouseX(Minecraft mc) {
        var w = mc.getWindow();
        return mc.mouseHandler.getScaledXPos(w) * w.getScreenWidth() / w.getGuiScaledWidth();
    }

    public static double mouseY(Minecraft mc) {
        var w = mc.getWindow();
        return mc.mouseHandler.getScaledYPos(w) * w.getScreenHeight() / w.getGuiScaledHeight();
    }

    /** The server's command tree, or null when this version doesn't expose it. */
    public static com.mojang.brigadier.CommandDispatcher<?> commands(ClientPacketListener c) {
        return null; // 26.4 no longer exposes the command tree on the client connection
    }

    /** Whether the explosion pushed this player. */
    public static boolean explosionPushedUs(ClientboundExplodePacket p) {
        return false; // 26.4 dropped the knockback field from the explosion packet
    }

    /** Undead and the like: poison and regeneration do nothing to them. */
    public static boolean ignoresPoisonAndRegen(LivingEntity e) {
        return e.typeHolder().is(EntityTypeTags.IMMUNE_TO_POISON) || e.typeHolder().is(EntityTypeTags.IMMUNE_TO_REGENERATION);
    }

    public static boolean canPlaceWater(LiquidBlockContainer c, LivingEntity e, BlockGetter level, BlockPos pos, BlockState s) {
        return c.canPlaceLiquid(e, level, pos, s, Fluids.WATER.defaultFluidState());
    }

    /** What LivingEntity.jumpInLiquid takes on this version. */
    public static List<Holder<Fluid>> liquid(TagKey<Fluid> tag) {
        return List.of((tag == FluidTags.LAVA ? Fluids.LAVA : Fluids.WATER).defaultFluidState().typeHolder());
    }

    public static RandomState randomState(HolderLookup.RegistryLookup<NormalNoise> noises, long seed, NoiseGeneratorSettings settings) {
        return RandomState.createForTesting(noises, seed, settings);
    }

    public static boolean solidLayerUsesBlockFormat() {
        return false; // 26.4 layers carry a pipeline instead of a vertex format; the renderer takes its safe path
    }

    public static RenderPass openPass(Supplier<String> label, RenderTarget target) {
        return RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                label, RenderPassLayouts.COLOR_DEPTH, target.getColorTextureView(), Optional.empty(), target.getDepthTextureView(), OptionalDouble.empty());
    }

    /** What RenderSetup.builder takes on this version: 26.4 asks for a pipeline per transparency stage. */
    public static java.util.function.Function<net.minecraft.client.renderer.oit.OitStage, com.mojang.blaze3d.pipeline.RenderPipeline> forSetup(com.mojang.blaze3d.pipeline.RenderPipeline p) {
        return stage -> p;
    }

    /** The vanilla pipeline registry, seen through Baritone's mixin accessor. */
    public static baritone.utils.accessor.IRenderPipelines pipelines() {
        return (baritone.utils.accessor.IRenderPipelines) new RenderPipelines();
    }

    /** Mouse and partial tick for the newer one-argument screen render call; unused on this version. */
    public static int guiMouseX(GuiGraphicsExtractor g) {
        return g.mouseX();
    }

    public static int guiMouseY(GuiGraphicsExtractor g) {
        return g.mouseY();
    }

    public static float guiPartialTicks(GuiGraphicsExtractor g) {
        return g.partialTicks();
    }
}
