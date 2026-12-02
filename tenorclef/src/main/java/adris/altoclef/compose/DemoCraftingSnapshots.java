package adris.altoclef.compose;

import adris.altoclef.tasks.replenish.ContainerSlotSnapshot;
import adris.altoclef.util.ItemComponentReader;
import adris.altoclef.util.helpers.StorageHelper;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.CraftingScreenHandler;
import net.minecraft.screen.ScreenHandler;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Client-visible 3x3 crafting table snapshot adapter for teach-by-demonstration recording and replay.
 * Slot layout of {@link CraftingScreenHandler}: slot 0 = output preview, slots 1..9 = 3x3 grid,
 * slots 10..45 = 36 player inventory slots.
 */
public final class DemoCraftingSnapshots {

    public static final int OUTPUT_SLOT = 0;
    public static final int GRID_START = 1;
    public static final int GRID_END_EXCLUSIVE = 10;
    public static final int PLAYER_START = 10;
    public static final int EXPECTED_SLOTS = 46;

    private DemoCraftingSnapshots() {
    }

    public static boolean isCraftingTableHandler(ScreenHandler handler) {
        return handler instanceof CraftingScreenHandler && handler.slots.size() >= EXPECTED_SLOTS;
    }

    public static DemoCraftingSnapshot capture(ScreenHandler handler) {
        ItemStack outStack = handler.slots.get(OUTPUT_SLOT).getStack();
        String outId = (outStack == null || outStack.isEmpty())
                ? "" : ContainerSlotSnapshot.normalizeOrEmpty(ItemComponentReader.itemId(outStack));
        int outCount = (outStack == null || outStack.isEmpty()) ? 0 : outStack.getCount();

        Map<String, Integer> grid = new LinkedHashMap<>();
        for (int i = GRID_START; i < GRID_END_EXCLUSIVE && i < handler.slots.size(); i++) {
            ItemStack st = handler.slots.get(i).getStack();
            if (st != null && !st.isEmpty()) {
                String id = ContainerSlotSnapshot.normalizeOrEmpty(ItemComponentReader.itemId(st));
                if (!id.isEmpty()) {
                    grid.merge(id, st.getCount(), Integer::sum);
                }
            }
        }

        Map<String, Integer> player = new LinkedHashMap<>();
        for (int i = PLAYER_START; i < handler.slots.size(); i++) {
            ItemStack st = handler.slots.get(i).getStack();
            if (st != null && !st.isEmpty()) {
                String id = ContainerSlotSnapshot.normalizeOrEmpty(ItemComponentReader.itemId(st));
                if (!id.isEmpty()) {
                    player.merge(id, st.getCount(), Integer::sum);
                }
            }
        }

        ItemStack cursor = StorageHelper.getItemStackInCursorSlot();
        String cursorId = (cursor == null || cursor.isEmpty())
                ? "" : ContainerSlotSnapshot.normalizeOrEmpty(ItemComponentReader.itemId(cursor));
        int cursorCount = (cursor == null || cursor.isEmpty()) ? 0 : cursor.getCount();

        return new DemoCraftingSnapshot(outId, outCount, grid, player, cursorId, cursorCount);
    }
}
