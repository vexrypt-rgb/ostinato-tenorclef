package adris.altoclef.util.helpers;

import adris.altoclef.util.baritone.BaritoneQueries;
import adris.altoclef.multiversion.ScreenVer;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.TaskCatalogue;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.mixins.AbstractFurnaceScreenHandlerAccessor;
import adris.altoclef.multiversion.item.ItemVer;
import adris.altoclef.multiversion.ToolMaterialVer;
import adris.altoclef.multiversion.versionedfields.Blocks;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.tasks.CraftInInventoryTask;
import adris.altoclef.trackers.storage.ItemStorageTracker;
import adris.altoclef.util.CraftingRecipe;
import adris.altoclef.util.ItemTarget;
import adris.altoclef.util.MiningRequirement;
import adris.altoclef.util.RecipeTarget;
import adris.altoclef.util.slots.CraftingTableSlot;
import adris.altoclef.util.slots.CursorSlot;
import adris.altoclef.util.slots.PlayerSlot;
import adris.altoclef.util.slots.Slot;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.option.GameOptionsScreen;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
//#if MC < 260000
import net.minecraft.item.*;
//#else
//$$ import net.minecraft.world.item.BlockItem;
//$$ import net.minecraft.world.item.Item;
//$$ import net.minecraft.world.item.ItemStack;
//$$ import net.minecraft.world.item.Items;
//$$ import net.minecraft.world.item.ShieldItem;
//#endif
//#if MC >= 12102
//$$ import net.minecraft.registry.tag.TagKey;
//#endif
//#if MC < 260000
import net.minecraft.screen.*;
//#else
//$$ import net.minecraft.world.inventory.AbstractFurnaceMenu;
//$$ import net.minecraft.world.inventory.BlastFurnaceMenu;
//$$ import net.minecraft.world.inventory.BrewingStandMenu;
//$$ import net.minecraft.world.inventory.CraftingMenu;
//$$ import net.minecraft.world.inventory.FurnaceMenu;
//$$ import net.minecraft.world.inventory.ChestMenu;
//$$ import net.minecraft.world.inventory.InventoryMenu;
//$$ import net.minecraft.world.inventory.ContainerData;
//$$ import net.minecraft.world.inventory.AbstractContainerMenu;
//$$ import net.minecraft.world.inventory.MerchantMenu;
//$$ import net.minecraft.world.inventory.SmokerMenu;
//#endif
import org.apache.commons.lang3.ArrayUtils;

import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Helper functions for interpreting containers/slots/windows/inventory
 */
@SuppressWarnings("rawtypes")
public class StorageHelper {

    public static List<PlayerSlot> INACCESSIBLE_PLAYER_SLOTS = Stream.concat(Stream.of(PlayerSlot.CRAFT_INPUT_SLOTS), Stream.of(PlayerSlot.ARMOR_SLOTS)).toList();
    private static final int OFF_HAND_SLOT = 40;

    public static void closeScreen() {
        PlayerEntity player = BotClientBridge.player();
        if (player == null)
            return;
        if (BotClientBridge.isHeadless()) {
            BotClientBridge.closeScreen();
            return;
        }
        Screen screen = BotClientBridge.currentScreenOrNull();
        if (
                screen != null &&
                        !(screen instanceof GameMenuScreen) &&
                        !(screen instanceof GameOptionsScreen) &&
                        !(screen instanceof ChatScreen)) {
            // Close the screen if we're in-game
            BotClientBridge.closeScreen();
        }
    }

    public static ItemStack getItemStackInSlot(Slot slot) {
        PlayerEntity player = BotClientBridge.player();
        if (player == null)
            return ItemStack.EMPTY;
        // Cursor slot
        if (Slot.isCursor(slot)) {
            return StorageHelper.getItemStackInCursorSlot();
        }
        // Inventory slot when inventory is NOT open
        PlayerInventory inv = player.getInventory();
        if (inv != null) {
            if (slot.equals(PlayerSlot.OFFHAND_SLOT))
                return inv.offHand.stream().findFirst().orElse(ItemStack.EMPTY);
            if (slot.equals(PlayerSlot.ARMOR_HELMET_SLOT))
                return inv.getArmorStack(3);
            if (slot.equals(PlayerSlot.ARMOR_CHESTPLATE_SLOT))
                return inv.getArmorStack(2);
            if (slot.equals(PlayerSlot.ARMOR_LEGGINGS_SLOT))
                return inv.getArmorStack(1);
            if (slot.equals(PlayerSlot.ARMOR_BOOTS_SLOT))
                return inv.getArmorStack(0);
        }
        try {
            // We might have messed up and opened the wrong slot.
            net.minecraft.screen.slot.Slot mcSlot = player.currentScreenHandler.getSlot(slot.getWindowSlot());
            return (mcSlot != null) ? mcSlot.getStack() : ItemStack.EMPTY;
        } catch (Exception e) {
            Debug.logWarning("Screen Slot Error (ignored)");
            e.printStackTrace();
            return ItemStack.EMPTY;
        }
    }

    public static MiningRequirement getCurrentMiningRequirement() {
        MiningRequirement[] order = new MiningRequirement[]{
                MiningRequirement.DIAMOND, MiningRequirement.IRON, MiningRequirement.STONE, MiningRequirement.WOOD
        };
        for (MiningRequirement check : order) {
            if (miningRequirementMet(check)) {
                return check;
            }
        }
        return MiningRequirement.HAND;
    }

    private static boolean h(boolean inventoryOnly, Item... items) {
        if (inventoryOnly) {
            return AltoClef.getInstance().getItemStorage().hasItemInventoryOnly(items);
        }
        return AltoClef.getInstance().getItemStorage().hasItem(items);
    }

    /**
     * Ostinato: copper pickaxes (26.x) mine what stone ones do (same incorrect_for_*_tool tag). Without this the bot
     * with only a copper pickaxe crafted a stone one before every stone-tier ore.
     */
    private static boolean copperPick(boolean inventoryOnly) {
        Item copper = adris.altoclef.tasks.speedrun.testrun2.McCompat.item("copper_pickaxe");
        return copper != null && h(inventoryOnly, copper);
    }

    private static boolean miningRequirementMetInner(boolean inventoryOnly, MiningRequirement requirement) {
        // A golden pickaxe is WOOD tier, not stone and certainly not iron: ToolMaterialVer.getMiningLevel maps
        // ToolMaterials.GOLD to 0, the same as WOOD (gold is fast and fragile, not deep). It used to be listed under
        // STONE and IRON here, so a bot holding only a golden pickaxe answered "STONE/IRON met", MineAndCollectTask
        // skipped SatisfyMiningRequirementTask, and the gather ran on iron ore / gold ore / redstone / diamond for no
        // drops until its timeout. ResourceTask's satisfiable-block filter (which asks the game itself through
        // MiningRequirement.getMinimumRequirementForBlock -> isSuitableFor) then kept such targets in the plan.
        return switch (requirement) {
            case HAND -> true;
            case WOOD ->
                    h(inventoryOnly, Items.WOODEN_PICKAXE) || h(inventoryOnly, Items.GOLDEN_PICKAXE) || h(inventoryOnly, Items.STONE_PICKAXE) || copperPick(inventoryOnly) || h(inventoryOnly, Items.IRON_PICKAXE) || h(inventoryOnly, Items.DIAMOND_PICKAXE) || h(inventoryOnly, Items.NETHERITE_PICKAXE);
            case STONE ->
                    h(inventoryOnly, Items.STONE_PICKAXE) || copperPick(inventoryOnly) || h(inventoryOnly, Items.IRON_PICKAXE) || h(inventoryOnly, Items.DIAMOND_PICKAXE) || h(inventoryOnly, Items.NETHERITE_PICKAXE);
            case IRON ->
                    h(inventoryOnly, Items.IRON_PICKAXE) || h(inventoryOnly, Items.DIAMOND_PICKAXE) || h(inventoryOnly, Items.NETHERITE_PICKAXE);
            case DIAMOND ->
                    h(inventoryOnly, Items.DIAMOND_PICKAXE) || h(inventoryOnly, Items.NETHERITE_PICKAXE);
            default -> {
                Debug.logError("You missed a spot");
                yield false;
            }
        };
    }

    public static boolean miningRequirementMet(MiningRequirement requirement) {
        return miningRequirementMetInner(false, requirement);
    }

    public static boolean miningRequirementMetInventory(MiningRequirement requirement) {
        return miningRequirementMetInner(true, requirement);
    }

    public static Optional<Slot> getBestToolSlot(AltoClef mod, BlockState state) {
        // TODO: mod.configState.silkTouchOverrideMode {
        //      DONT_CARE (Default)
        //      PREFER (Always use silk touch if we have)
        //      AVOID  (Don't use silk touch if we can)
        //  }
        if (state.getBlock().getHardness() == 0) return Optional.ofNullable(PlayerSlot.getEquipSlot());

        Slot bestToolSlot = null;
        double highestSpeed = Double.NEGATIVE_INFINITY;
        for (Slot slot : Slot.getCurrentScreenSlots()) {
            if (!slot.isSlotInPlayerInventory())
                continue;
            ItemStack stack = getItemStackInSlot(slot);
            //#if MC < 12102
            if (stack.getItem() instanceof ToolItem) {
            //#else
            //$$ if (ItemHelper.isTool(stack.getItem())) {
            //#endif
                if (stack.getItem().getDefaultStack().isSuitableFor(state)) {
                    if (shouldSaveStack(mod,  state.getBlock(), stack)) continue;

                    //#if MC < 12102
                    double speed = BaritoneQueries.get().toolSpeedVsBlock(stack, state);
                    //#else
                    //$$ double speed = stack.getMiningSpeedMultiplier(state);
                    //#endif
                    if (speed > highestSpeed) {
                        highestSpeed = speed;
                        bestToolSlot = slot;
                    }
                }
            }
            if (stack.getItem() == Items.SHEARS) {
                // Shears take priority over leaf blocks.
                if (ItemHelper.areShearsEffective(state.getBlock())) {
                    bestToolSlot = slot;
                    break;
                }
            }
        }
        return Optional.ofNullable(bestToolSlot);
    }

    // if the iron pickaxes durability is low, we do not have diamond pickaxe and are not mining diamonds, do not use it
    public static boolean shouldSaveStack(AltoClef mod,Block block, ItemStack stack) {
        if (!stack.getItem().equals(Items.IRON_PICKAXE) || mod.getItemStorage().hasItem(Items.DIAMOND_PICKAXE)) return false;

        boolean diamondRelatedBlock = block.equals(Blocks.DIAMOND_BLOCK) || block.equals(Blocks.DIAMOND_ORE) || block.equals(Blocks.DEEPSLATE_DIAMOND_ORE);

        // if the durability is really low, mine only diamond related stuff
        if (stack.getDamage()+8 > stack.getMaxDamage()) {
            return diamondRelatedBlock;
        }

        // if the durability gets low, mine only things we have to
        if (stack.getDamage()+30 > stack.getMaxDamage()) {
            return !MiningRequirement.getMinimumRequirementForBlock(block).equals(MiningRequirement.IRON);
        }


        return false;
    }

    // Gets a slot with an item we can throw away
    public static Optional<Slot> getGarbageSlot(AltoClef mod) {
        // Throwaway items, but keep a few for building.
        Slot throwawayStackSlot = null;
        int throwawayStackBlockCount = Integer.MAX_VALUE;

        int totalBlockCount = 0;
        if (!mod.getItemStorage().getSlotsWithItemPlayerInventory(false, mod.getModSettings().getThrowawayItems(mod)).isEmpty()) {
            for (Slot slot : mod.getItemStorage().getSlotsWithItemPlayerInventory(false, mod.getModSettings().getThrowawayItems(mod))) {
                // Our cursor slot is NOT a garbage slot
                if (Slot.isCursor(slot))
                    continue;
                ItemStack stack = StorageHelper.getItemStackInSlot(slot);
                if (!ItemHelper.canThrowAwayStack(mod, stack))
                    continue;
                if (stack.getItem() instanceof BlockItem) {
                    totalBlockCount += stack.getCount();

                    if (stack.getCount() < throwawayStackBlockCount) {
                        throwawayStackBlockCount = stack.getCount();
                        throwawayStackSlot = slot;
                    }
                } else {
                    // Throw away this non-block immediately.
                    return Optional.of(slot);
                }
            }
        }


        if (throwawayStackSlot != null && totalBlockCount-throwawayStackBlockCount > mod.getModSettings().getReservedBuildingBlockCount()) {
            return Optional.of(throwawayStackSlot);
        }

        // Try throwing away lower tier tools
        //#if MC < 12102
        final HashMap<Class, Integer> bestMaterials = new HashMap<>();
        final HashMap<Class, Slot> bestToolSlot = new HashMap<>();
        //#else
        //$$ final HashMap<TagKey<Item>, Double> bestMaterials = new HashMap<>();
        //$$ final HashMap<TagKey<Item>, Slot> bestToolSlot = new HashMap<>();
        //#endif

        for (Slot slot : PlayerSlot.getCurrentScreenSlots()) {
            ItemStack stack = StorageHelper.getItemStackInSlot(slot);
            if (!ItemHelper.canThrowAwayStack(mod, stack))
                continue;

            Item item = stack.getItem();

            //#if MC < 12102
            if (!(item instanceof ToolItem tool)) continue;

            Class clazz = tool.getClass();

            int level = ToolMaterialVer.getMiningLevel(tool);
            int prevBest = bestMaterials.getOrDefault(clazz, 0);

            if (level > prevBest) {
                // We had a WORSE tool before.
                if (bestMaterials.containsKey(clazz)) {
                    return Optional.of(bestToolSlot.get(clazz));
                }

                bestMaterials.put(clazz, level);
                bestToolSlot.put(clazz, slot);
            } else if (level < prevBest) {
                // We found something WORSE!
                return Optional.of(slot);
            }
            //#else
            //$$ var family = ItemHelper.toolFamily(item);
            //$$ if (family == null) continue;
            //$$ double quality = ItemHelper.toolQuality(item);
            //$$ double prevBest = bestMaterials.getOrDefault(family, -1.0);
            //$$ if (quality > prevBest) {
            //$$     if (bestMaterials.containsKey(family)) {
            //$$         return Optional.of(bestToolSlot.get(family));
            //$$     }
            //$$     bestMaterials.put(family, quality);
            //$$     bestToolSlot.put(family, slot);
            //$$ } else if (prevBest >= 0 && quality < prevBest) {
            //$$     return Optional.of(slot);
            //$$ }
            //#endif
        }

        // Now we're getting desparate
        if (mod.getModSettings().shouldThrowawayUnusedItems()) {

            // Also uh calculate how much food we have.
            int calcTotalFoodScore = 0;

            // Get all non-important items. For now there is no measure of value.
            final List<Slot> possibleSlots = new ArrayList<>();
            for (Slot slot : PlayerSlot.getCurrentScreenSlots()) {
                ItemStack stack = StorageHelper.getItemStackInSlot(slot);
                // If we're an armor slot, don't count us.
                if (slot instanceof PlayerSlot playerSlot) {
                    if (ArrayUtils.contains(PlayerSlot.ARMOR_SLOTS, playerSlot) ||
                            playerSlot.getWindowSlot() == PlayerSlot.OFFHAND_SLOT.getWindowSlot()) {
                        continue;
                    }
                }
                // Throw away-able slots are good!
                if (ItemHelper.canThrowAwayStack(mod, stack)) {
                    possibleSlots.add(slot);
                }
                if (ItemVer.isFood(stack)) {
                    calcTotalFoodScore += Objects.requireNonNull(ItemVer.getFoodComponent(stack.getItem())).getHunger();
                }
            }

            final int totalFoodScore = calcTotalFoodScore;

            if (!possibleSlots.isEmpty()) {
                return possibleSlots.stream().min((leftSlot, rightSlot) -> {
                    ItemStack left = StorageHelper.getItemStackInSlot(leftSlot),
                            right = StorageHelper.getItemStackInSlot(rightSlot);
                    //#if MC < 12102
                    boolean leftIsTool = left.getItem() instanceof ToolItem;
                    boolean rightIsTool = right.getItem() instanceof ToolItem;
                    // Prioritize tools over materials.
                    if (rightIsTool && !leftIsTool) {
                        return -1;
                    } else if (leftIsTool && !rightIsTool) {
                        return 1;
                    }
                    if (rightIsTool) {
                        // Prioritize material type, then durability.
                        ToolItem leftTool = (ToolItem) left.getItem();
                        ToolItem rightTool = (ToolItem) right.getItem();
                        if (ToolMaterialVer.getMiningLevel(leftTool) != ToolMaterialVer.getMiningLevel(rightTool))
                            return ToolMaterialVer.getMiningLevel(leftTool) - ToolMaterialVer.getMiningLevel(rightTool);
                        // We want less damage.
                        return left.getDamage() - right.getDamage();
                    }
                    //#else
                    //$$ boolean leftIsTool = ItemHelper.isTool(left.getItem());
                    //$$ boolean rightIsTool = ItemHelper.isTool(right.getItem());
                    //$$ if (rightIsTool && !leftIsTool) {
                    //$$     return -1;
                    //$$ } else if (leftIsTool && !rightIsTool) {
                    //$$     return 1;
                    //$$ }
                    //$$ if (rightIsTool) {
                    //$$     double leftQuality = ItemHelper.toolQuality(left.getItem());
                    //$$     double rightQuality = ItemHelper.toolQuality(right.getItem());
                    //$$     if (leftQuality != rightQuality) {
                    //$$         return Double.compare(leftQuality, rightQuality);
                    //$$     }
                    //$$     return left.getDamage() - right.getDamage();
                    //$$ }
                    //#endif

                    // Prioritize food over other things if we lack food.
                    boolean lacksFood = totalFoodScore < 8;
                    boolean leftIsFood = ItemVer.isFood(left) && left.getItem() != Items.SPIDER_EYE;
                    boolean rightIsFood = ItemVer.isFood(right) && right.getItem() != Items.SPIDER_EYE;
                    if (lacksFood) {
                        if (rightIsFood && !leftIsFood) {
                            return -1;
                        } else if (leftIsFood && !rightIsFood) {
                            return 1;
                        }
                    }
                    // If both are food, pick the better cost.
                    if (leftIsFood && rightIsFood) {
                        assert ItemVer.getFoodComponent(left.getItem()) != null;
                        assert ItemVer.getFoodComponent(right.getItem()) != null;
                        int leftCost = ItemVer.getFoodComponent(left.getItem()).getHunger() * left.getCount(),
                                rightCost = ItemVer.getFoodComponent(right.getItem()).getHunger() * right.getCount();
                        return -1 * (leftCost - rightCost);
                    }

                    // Just discard the one with the smallest quantity, but this doesn't really matter.
                    return left.getCount() - right.getCount();
                });
            }
        }
        return Optional.empty();
    }

    public static int getNumberOfThrowawayBlocks(AltoClef mod) {
        int totalBlockThrowaways = 0;
        if (!mod.getItemStorage().getSlotsWithItemPlayerInventory(false, mod.getModSettings().getThrowawayItems(mod)).isEmpty()) {
            for (Slot slot : mod.getItemStorage().getSlotsWithItemPlayerInventory(false, mod.getModSettings().getThrowawayItems(mod))) {
                // Our cursor slot is NOT a garbage slot
                ItemStack stack = StorageHelper.getItemStackInSlot(slot);
                if (!ItemHelper.canThrowAwayStack(mod, stack))
                    continue;
                if (stack.getItem() instanceof BlockItem) {
                    totalBlockThrowaways += stack.getCount();
                }
            }
        }
        return totalBlockThrowaways;
    }

    public static Optional<Slot> getSlotWithThrowawayBlock(AltoClef mod) {
        return getSlotWithThrowawayBlock(mod, false);
    }
    public static Optional<Slot> getSlotWithThrowawayBlock(AltoClef mod, boolean limitToHotbar) {
        final List<Slot> throwawayBlockItems = new ArrayList<>();
        int totalBlockThrowaways = 0;
        if (!mod.getItemStorage().getSlotsWithItemPlayerInventory(false, mod.getModSettings().getThrowawayItems(mod)).isEmpty()) {
            for (Slot slot : mod.getItemStorage().getSlotsWithItemPlayerInventory(false, mod.getModSettings().getThrowawayItems(mod))) {
                // Our cursor slot is NOT a garbage slot
                if (Slot.isCursor(slot))
                    continue;
                if(limitToHotbar && (slot.getInventorySlot() > 8 || slot.getInventorySlot() < 0))
                    continue;
                ItemStack stack = StorageHelper.getItemStackInSlot(slot);
                if (!ItemHelper.canThrowAwayStack(mod, stack))
                    continue;
                if (stack.getItem() instanceof BlockItem) {
                    totalBlockThrowaways += stack.getCount();
                    throwawayBlockItems.add(slot);
                }
            }
        }
        if (!throwawayBlockItems.isEmpty()) {
            for (Slot throwawayBlockItem : throwawayBlockItems) {
                return Optional.ofNullable(throwawayBlockItem);
            }
        }
        return Optional.empty();
    }



    public static int countMatchingInventory(AltoClef mod, ItemTarget target, boolean includeCursor) {
        if (target == null || target.isEmpty()) {
            return 0;
        }
        if (!target.hasStackFilter()) {
            int count = mod.getItemStorage().getItemCountInventoryOnly(target.getMatches());
            if (!includeCursor) {
                ItemStack cursorStack = getItemStackInCursorSlot();
                if (target.matches(cursorStack.getItem())) {
                    count -= cursorStack.getCount();
                }
            }
            return Math.max(0, count);
        }
        int total = 0;
        for (ItemStack stack : mod.getItemStorage().getItemStacksPlayerInventory(includeCursor)) {
            if (target.matches(stack)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    /**
     * @return whether EVERY item target in {@code targetsToMeet} is met in our inventory or conversion slots.
     */
    public static boolean itemTargetsMet(AltoClef mod, ItemTarget... targetsToMeet) {
        return Arrays.stream(targetsToMeet).allMatch(target -> {
            if (target.hasStackFilter()) {
                return countMatchingInventory(mod, target, true) >= target.getTargetCount();
            }
            return mod.getItemStorage().getItemCount(target.getMatches()) >= target.getTargetCount();
        });
    }

    /**
     * AVOID using this unless it's the end goal to keep an item in our inventory.
     *
     * @return whether EVERY item target in {@code targetsToMeet} is strictly in our inventory.
     */
    public static boolean itemTargetsMetInventory(ItemTarget... targetsToMeet) {
        AltoClef mod = AltoClef.getInstance();
        return Arrays.stream(targetsToMeet).allMatch(target -> countMatchingInventory(mod, target, true) >= target.getTargetCount());
    }

    /**
     * Same as {@code itemTargetsMetInventory} but it ignores the cursor slot.
     */
    public static boolean itemTargetsMetInventoryNoCursor(ItemTarget... targetsToMeet) {
        AltoClef mod = AltoClef.getInstance();
        return Arrays.stream(targetsToMeet).allMatch(target -> countMatchingInventory(mod, target, false) >= target.getTargetCount());
    }

    public static boolean isArmorEquipped(Item... any) {
        PlayerEntity player = AltoClef.getInstance().getPlayer();

        for (Item item : any) {
            //#if MC < 12102
            if (item instanceof ArmorItem armor) {
                ItemStack equippedStack = player.getEquippedStack(armor.getSlotType());
                if (equippedStack.getItem().equals(item))
                    return true;
            }
            //#else
            //$$ net.minecraft.entity.EquipmentSlot armorSlot = ItemHelper.getArmorSlot(item);
            //$$ if (armorSlot != null) {
            //$$     ItemStack equippedStack = player.getEquippedStack(armorSlot);
            //$$     if (equippedStack.getItem().equals(item))
            //$$         return true;
            //$$ }
            //#endif
            if (item instanceof ShieldItem shield) {
                ItemStack equippedStack = player.getInventory().getStack(OFF_HAND_SLOT);
                if (equippedStack.getItem().equals(shield))
                    return true;
            }
        }
        return false;
    }

    public static int getBuildingMaterialCount() {
        return AltoClef.getInstance().getItemStorage().getItemCount(
                Arrays.stream(AltoClef.getInstance().getModSettings().getThrowawayItems(true))
                .filter(item -> item instanceof BlockItem && !item.equals(Items.GRAVEL) && !item.equals(Items.SAND)).toArray(Item[]::new)
        );
    }

    public static int getItemCount(AltoClef mod, Item... items) {
        return mod.getItemStorage().getItemCount(items);
    }

    /** Whether the player inventory contains any of the given items. */
    public static boolean itemInventoryIncludes(AltoClef mod, Item... items) {
        return mod.getItemStorage().hasItem(items);
    }

    /** Whether any of the given items is currently in hotbar slots 0-8. */
    public static boolean isItemInHotbar(AltoClef mod, Item... items) {
        for (Slot slot : mod.getItemStorage().getSlotsWithItemPlayerInventory(false, items)) {
            int inv = slot.getInventorySlot();
            if (inv >= 0 && inv < 9) {
                return true;
            }
        }
        return false;
    }

    /** Overload matching WIP call sites that pass mod explicitly. */
    public static boolean miningRequirementMetInventory(AltoClef mod, MiningRequirement requirement) {
        return miningRequirementMetInventory(requirement);
    }

    /** Overload matching WIP call sites that pass mod explicitly. */
    public static int calculateInventoryFoodScore(AltoClef mod) {
        return calculateInventoryFoodScore();
    }

    /** Overload matching WIP call sites that pass mod explicitly. */
    public static boolean isArmorEquipped(AltoClef mod, Item... any) {
        return isArmorEquipped(any);
    }

    private static boolean isScreenOpenInner(Predicate<ScreenHandler> pNotNull) {
        PlayerEntity player = BotClientBridge.player();
        if (player != null)
            return pNotNull.test(player.currentScreenHandler);
        return false;
    }

    public static boolean isBigCraftingOpen() {
        return isScreenOpenInner(screen -> screen instanceof CraftingScreenHandler);
    }

    public static boolean isPlayerInventoryOpen() {
        return isScreenOpenInner(screen -> screen instanceof PlayerScreenHandler);
    }

    public static boolean isFurnaceOpen() {
        return isScreenOpenInner(screen -> screen instanceof FurnaceScreenHandler);
    }

    public static boolean isChestOpen() {
        return isScreenOpenInner(screen -> screen instanceof GenericContainerScreenHandler);
    }

    public static boolean isSmokerOpen() {
        return isScreenOpenInner(screen -> screen instanceof SmokerScreenHandler);
    }

    public static boolean isBlastFurnaceOpen() {
        return isScreenOpenInner(screen -> screen instanceof BlastFurnaceScreenHandler);
    }

    public static boolean isMerchantOpen() {
        return isScreenOpenInner(screen -> screen instanceof MerchantScreenHandler);
    }

    public static boolean isBrewingStandOpen() {
        return isScreenOpenInner(screen -> screen instanceof BrewingStandScreenHandler);
    }

    public static boolean isArmorEquippedAll(Item... items) {
        return Arrays.stream(items).allMatch(item -> isArmorEquipped(item));
    }

    public static boolean isEquipped(Item... items) {
        return ArrayUtils.contains(items, StorageHelper.getItemStackInSlot(PlayerSlot.getEquipSlot()).getItem());
    }

    public static int calculateInventoryFoodScore() {
        ItemStorageTracker itemStorage = AltoClef.getInstance().getItemStorage();

        int result = 0;
        if (!itemStorage.getItemStacksPlayerInventory(true).isEmpty()) {
            for (ItemStack stack : itemStorage.getItemStacksPlayerInventory(true)) {
                if (ItemVer.isFood(stack))
                    result += Objects.requireNonNull(ItemVer.getFoodComponent(stack.getItem())).getHunger() * stack.getCount();
            }
        }
        return result;
    }

    public static double calculateInventoryFuelCount(AltoClef mod) {
        double result = 0;
        if (!mod.getItemStorage().getItemStacksPlayerInventory(true).isEmpty()) {
            for (ItemStack stack : mod.getItemStorage().getItemStacksPlayerInventory(true)) {
                if (mod.getModSettings().isSupportedFuel(stack.getItem())) {
                    result += ItemHelper.getFuelAmount(stack.getItem()) * stack.getCount();
                }
            }
        }
        return result;
    }

    /**
     * Returns whether we have the items in our inventory (or currently crafting)
     */
    @SuppressWarnings("BooleanMethodIsAlwaysInverted")
    public static boolean hasRecipeMaterialsOrTarget(AltoClef mod, RecipeTarget... targets) {
        HashMap<Integer, Integer> slotUsedCounts = new HashMap<>();
        for (RecipeTarget target : targets) {
            CraftingRecipe recipe = target.getRecipe();
            int need = 0;
            if (target.getOutputItem() != null) {
                need = target.getTargetCount();
                need -= mod.getItemStorage().getItemCount(target.getOutputItem());
            }
            // need holds how many items we need to CRAFT
            // However, a crafting recipe can output more than 1 of an item.
            int materialsPerSlotNeeded = (int) Math.ceil((float) need / target.getRecipe().outputCount());
            for (int i = 0; i < materialsPerSlotNeeded; ++i) {
                for (int slot = 0; slot < recipe.getSlotCount(); ++slot) {
                    ItemTarget needs = recipe.getSlot(slot);

                    // Satisfied by default.
                    if (needs == null || needs.isEmpty()) continue;

                    // do NOT include craft or armor slots. This would include the OUTPUT (which we DO NOT want)
                    List<Slot> slotsWithItem = mod.getItemStorage().getSlotsWithItemPlayerInventory(false, needs.getMatches());

                    // Other slots may have our crafting supplies.
                    ScreenHandler screen = mod.getPlayer().currentScreenHandler;
                    if (screen instanceof PlayerScreenHandler || screen instanceof CraftingScreenHandler) {
                        // Check crafting slots
                        boolean bigCrafting = (screen instanceof CraftingScreenHandler);
                        boolean bigRecipe = recipe.isBig();
                        for (int craftSlotIndex = 0; craftSlotIndex < (bigCrafting ? 9 : 4); ++craftSlotIndex) {
                            Slot craftSlot = bigCrafting ? CraftingTableSlot.getInputSlot(craftSlotIndex, bigRecipe) : PlayerSlot.getCraftInputSlot(craftSlotIndex);
                            ItemStack stack = StorageHelper.getItemStackInSlot(craftSlot);
                            if (needs.matches(stack.getItem())) {
                                slotsWithItem.add(craftSlot);
                            }
                        }
                    }

                    // Try to satisfy THIS slot.
                    boolean satisfied = false;
                    if (!slotsWithItem.isEmpty()) {
                        for (Slot checkSlot : slotsWithItem) {
                            int windowSlot = checkSlot.getWindowSlot();
                            if (!slotUsedCounts.containsKey(windowSlot)) {
                                slotUsedCounts.put(windowSlot, 0);
                            }
                            int usedFromSlot = slotUsedCounts.get(windowSlot);
                            ItemStack stack = StorageHelper.getItemStackInSlot(checkSlot);

                            if (usedFromSlot < stack.getCount()) {
                                slotUsedCounts.put(windowSlot, slotUsedCounts.get(windowSlot) + 1);
                                //Debug.logMessage("Satisfied " + slot + " with " + checkInvSlot);
                                satisfied = true;
                                break;
                            }
                        }
                    }

                    if (!satisfied) {
                        //Debug.logMessage("FAILED TO SATISFY " + slot + " : needs " + needs);
                        // We couldn't satisfy this slot in either the inventory or crafting output.
                        return false;
                    }
                }
            }
        }
        return true;
    }

    public static boolean hasCataloguedItem(AltoClef mod, String cataloguedName) {
        return mod.getItemStorage().hasItem(TaskCatalogue.getItemMatches(cataloguedName));
    }

    /**
     * There are slots in our inventory that can't be accessed by containers
     * <p>
     * Mainly the crafting + armor + shield slot.
     *
     * @return A slot of {@code withItem} that is inaccessible to open containers, or {@code Optional.empty} if there
     * are none.
     */
    public static Optional<Slot> getFilledInventorySlotInaccessibleToContainer(AltoClef mod, ItemTarget withItem) {
        // First check if we have anything within our regular inventory.
        if (!StorageHelper.isPlayerInventoryOpen() || withItem.isEmpty() || itemTargetsMetInventory(withItem)) {
            return Optional.empty();
        }
        // Then check our "invalid" slots for our item.
        for (Slot slot : INACCESSIBLE_PLAYER_SLOTS) {
            if (withItem.matches(getItemStackInSlot(slot).getItem())) {
                return Optional.of(slot);
            }
        }
        // Consider Cursor slot only if we have our player inventory open AND we're not crafting it...
        if (StorageHelper.isPlayerInventoryOpen() && withItem.matches(getItemStackInCursorSlot().getItem())) {
            Task current = mod.getUserTaskChain().getCurrentTask();
            if (current == null || !current.thisOrChildSatisfies(task -> {
                if (task instanceof CraftInInventoryTask invCraft) {
                    return withItem.matches(invCraft.getRecipeTarget().getOutputItem());
                }
                return false;
            })) {
                return Optional.of(CursorSlot.SLOT);
            }
        }
        return Optional.empty();
    }

    public static boolean isItemInaccessibleToContainer(AltoClef mod, ItemTarget item) {
        return getFilledInventorySlotInaccessibleToContainer(mod, item).isPresent();
    }

    public static ItemStack getItemStackInCursorSlot() {
        PlayerEntity player = BotClientBridge.player();
        if (player != null && player.currentScreenHandler != null) {
            return player.currentScreenHandler.getCursorStack();
        }
        return ItemStack.EMPTY;
    }

    public static int getBrewingStandFuel() {
        PlayerEntity player = BotClientBridge.player();
        if (player != null && player.currentScreenHandler instanceof BrewingStandScreenHandler stand)
            return getBrewingStandFuel(stand);
        return -1;
    }

    public static int getBrewingStandFuel(BrewingStandScreenHandler handler) {
        return handler.getFuel();
    }

    public static int getBrewingStandBrewTime() {
        PlayerEntity player = BotClientBridge.player();
        if (player != null && player.currentScreenHandler instanceof BrewingStandScreenHandler stand)
            return getBrewingStandBrewTime(stand);
        return -1;
    }

    public static int getBrewingStandBrewTime(BrewingStandScreenHandler handler) {
        // Yarn getBrewTime() == Mojang 26.3 BrewingStandMenu.getBrewingTicks() (remapped by the preprocessor).
        return handler.getBrewTime();
    }

    private static java.lang.reflect.Field cachedFurnaceDataField;
    private static boolean furnaceDataFieldLookedUp;

    private static int readFurnaceLitTicks(AbstractFurnaceScreenHandler handler) {
        if (handler instanceof AbstractFurnaceScreenHandlerAccessor acc) {
            return acc.getPropertyDelegate().get(0);
        }
        try {
            if (!furnaceDataFieldLookedUp) {
                furnaceDataFieldLookedUp = true;
                for (java.lang.reflect.Field f : AbstractFurnaceScreenHandler.class.getDeclaredFields()) {
                    if (PropertyDelegate.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        cachedFurnaceDataField = f;
                        break;
                    }
                }
            }
            if (cachedFurnaceDataField != null) {
                PropertyDelegate d = (PropertyDelegate) cachedFurnaceDataField.get(handler);
                if (d != null) {
                    return d.get(0);
                }
            }
        } catch (Throwable ignored) {
        }
        return handler.isBurning() ? 20 : 0;
    }

    public static double getFurnaceFuel(AbstractFurnaceScreenHandler handler) {
        return (double) readFurnaceLitTicks(handler) / 200.0;
    }

    public static double getSmokerFuel(AbstractFurnaceScreenHandler handler) {
        return (double) readFurnaceLitTicks(handler) / 200.0;
    }

    public static double getBlastFurnaceFuel(AbstractFurnaceScreenHandler handler) {
        return (double) readFurnaceLitTicks(handler) / 200.0;
    }

    public static double getFurnaceFuel() {
        PlayerEntity player = BotClientBridge.player();
        if (player != null && player.currentScreenHandler instanceof AbstractFurnaceScreenHandler furnace)
            return getFurnaceFuel(furnace);
        return -1;
    }

    public static double getSmokerFuel() {
        PlayerEntity player = BotClientBridge.player();
        if (player != null && player.currentScreenHandler instanceof AbstractFurnaceScreenHandler smoker)
            return getSmokerFuel(smoker);
        return -1;
    }

    public static double getBlastFurnaceFuel() {
        PlayerEntity player = BotClientBridge.player();
        if (player != null && player.currentScreenHandler instanceof AbstractFurnaceScreenHandler blastFurnace)
            return getBlastFurnaceFuel(blastFurnace);
        return -1;
    }

    public static double getFurnaceCookPercent(AbstractFurnaceScreenHandler handler) {
        return (double) handler.getCookProgress() / 24.0;
    }

    public static double getSmokerCookPercent(AbstractFurnaceScreenHandler handler) {
        return (double) handler.getCookProgress() / 24.0;
    }

    public static double getBlastFurnaceCookPercent(AbstractFurnaceScreenHandler handler) {
        return (double) handler.getCookProgress() / 24.0;
    }

    public static double getFurnaceCookPercent() {
        PlayerEntity player = BotClientBridge.player();
        if (player != null && player.currentScreenHandler instanceof AbstractFurnaceScreenHandler furnace)
            return getFurnaceCookPercent(furnace);
        return -1;
    }

    public static double getSmokerCookPercent() {
        PlayerEntity player = BotClientBridge.player();
        if (player != null && player.currentScreenHandler instanceof AbstractFurnaceScreenHandler smoker)
            return getSmokerCookPercent(smoker);
        return -1;
    }

    public static double getBlastFurnaceCookPercent() {
        PlayerEntity player = BotClientBridge.player();
        if (player != null && player.currentScreenHandler instanceof AbstractFurnaceScreenHandler blastFurnace)
            return getBlastFurnaceCookPercent(blastFurnace);
        return -1;
    }

    public static ItemTarget[] getAllInventoryItemsAsTargets(Predicate<Slot> accept) {
        HashMap<Item, Integer> counts = new HashMap<>();
        for (Slot slot : Slot.getCurrentScreenSlots()) {
            if (slot.isSlotInPlayerInventory() && accept.test(slot)) {
                ItemStack stack = getItemStackInSlot(slot);
                if (!stack.isEmpty()) {
                    counts.put(stack.getItem(), counts.getOrDefault(stack.getItem(), 0) + stack.getCount());
                }
            }
        }
        ItemTarget[] results = new ItemTarget[counts.size()];
        int i = 0;
        if (!counts.keySet().isEmpty()) {
            for (Item item : counts.keySet()) {
                results[i++] = new ItemTarget(item, counts.get(item));
            }
        }
        return results;
    }
}
