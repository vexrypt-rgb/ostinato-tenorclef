package adris.altoclef.tasks.container;

import adris.altoclef.AltoClef;
import adris.altoclef.TaskCatalogue;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.tasks.InteractWithBlockTask;
import adris.altoclef.tasks.construction.PlaceBlockNearbyTask;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.helpers.StorageHelper;
import net.minecraft.block.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.StonecutterScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.math.BlockPos;

import java.util.Optional;

/**
 * 100% vanilla-survival Stonecutter crafting task:
 * Ensures a {@code STONECUTTER} block is placed nearby, opens it, places {@code inputItem} in slot 0,
 * selects the recipe button matching {@code outputItem} via {@code clickButton}, and takes the output.
 */
public class CraftInStonecutterTask extends Task {

    private final Item inputItem;
    private final Item outputItem;
    private final int targetCount;
    private int clickCooldown;
    private int probeIndex;

    public CraftInStonecutterTask(Item inputItem, Item outputItem, int targetCount) {
        this.inputItem = inputItem;
        this.outputItem = outputItem;
        this.targetCount = Math.max(1, targetCount);
    }

    @Override
    protected void onStart() {
        clickCooldown = 0;
    }

    @Override
    protected Task onTick() {
        AltoClef mod = AltoClef.getInstance();
        if (mod.getItemStorage().getItemCount(outputItem) >= targetCount) {
            StorageHelper.closeScreen();
            return null;
        }

        if (!mod.getItemStorage().hasItem(inputItem)) {
            setDebugState("Gathering stonecutter input " + inputItem.getTranslationKey());
            return TaskCatalogue.getItemTask(inputItem, 1);
        }

        // Open stonecutter if not open
        ScreenHandler handler = mod.getPlayer().currentScreenHandler;
        if (!(handler instanceof StonecutterScreenHandler sc)) {
            Optional<BlockPos> nearest = mod.getBlockScanner().getNearestBlock(Blocks.STONECUTTER);
            if (nearest.isPresent() && nearest.get().isWithinDistance(mod.getPlayer().getPos(), 24.0)) {
                setDebugState("Opening Stonecutter at " + nearest.get().toShortString());
                return new InteractWithBlockTask(nearest.get());
            }
            if (!mod.getItemStorage().hasItem(Items.STONECUTTER)) {
                setDebugState("Crafting Stonecutter");
                return TaskCatalogue.getItemTask(Items.STONECUTTER, 1);
            }
            setDebugState("Placing Stonecutter nearby");
            return new PlaceBlockNearbyTask(Blocks.STONECUTTER);
        }

        if (clickCooldown > 0) {
            clickCooldown--;
            return null;
        }

        // Slot 0 = input, Slot 1 = output, slots 2..37 = player inventory
        if (sc.getSlot(0).getStack().isEmpty() || sc.getSlot(0).getStack().getItem() != inputItem) {
            for (int i = 2; i < sc.slots.size(); i++) {
                if (sc.getSlot(i).getStack().getItem() == inputItem) {
                    BotClientBridge.clickSlot(sc.syncId, i, 0, SlotActionType.QUICK_MOVE, mod.getPlayer());
                    clickCooldown = 4;
                    setDebugState("Moving input into Stonecutter");
                    return null;
                }
            }
            return null;
        }

        // Take output if it already matches outputItem
        if (!sc.getSlot(1).getStack().isEmpty() && sc.getSlot(1).getStack().getItem() == outputItem) {
            BotClientBridge.clickSlot(sc.syncId, 1, 0, SlotActionType.QUICK_MOVE, mod.getPlayer());
            clickCooldown = 4;
            setDebugState("Collecting Stonecutter output");
            return null;
        }

        // Cycle through available Stonecutter recipe buttons until output slot matches outputItem
        int count = sc.getAvailableRecipeCount();
        if (count > 0) {
            int btn = probeIndex % count;
            probeIndex++;
            BotClientBridge.clickButton(sc.syncId, btn);
            clickCooldown = 3;
            setDebugState("Selecting Stonecutter recipe #" + btn + "/" + count);
        }
        return null;
    }

    @Override
    protected void onStop(Task interruptTask) {
        StorageHelper.closeScreen();
    }

    @Override
    protected boolean isEqual(Task other) {
        return other instanceof CraftInStonecutterTask o
                && o.inputItem == this.inputItem
                && o.outputItem == this.outputItem
                && o.targetCount == this.targetCount;
    }

    @Override
    protected String toDebugString() {
        return "Stonecutter: " + inputItem + " -> " + outputItem;
    }

    @Override
    public boolean isFinished() {
        return AltoClef.getInstance().getItemStorage().getItemCount(outputItem) >= targetCount;
    }
}
