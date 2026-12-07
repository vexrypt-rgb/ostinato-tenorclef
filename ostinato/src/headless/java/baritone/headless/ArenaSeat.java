/*
 * Ostinato: one fighter as the arena sees it. New file.
 */
package baritone.headless;

/** A bot the arena can put in a match: its player name, whether it can fight now, its death count, and its command line. */
public interface ArenaSeat {

    String name();

    /** In the world, loaded, alive. */
    boolean ready();

    /** Deaths since the bot connected; the arena compares it with the count at the match start. */
    int deaths();

    /** A bot command line, as the control port takes it ("pvp Foe", "pvp stop"). */
    void command(String line);

    /** The combat model this fighter's next fights are fought with (null: the heuristic alone). */
    default void model(Object model) {
    }

    /**
     * Ostinato: the item ids the fighter holds now (hotbar, inventory, armour, offhand), as its client sees them: the
     * academy's kit check compares them with the kit it gave. Null when this seat cannot tell.
     */
    default java.util.Set<String> items() {
        return null;
    }

    /** Ostinato: record this fighter's fights as training data under {@code tag} (null: stop recording). */
    default void dataset(String tag) {
    }

    /** Ostinato: the fleet's shared learner this fighter tunes with (a {@code FleetSpsa}; null: none). */
    default void tuning(Object learner) {
    }

    /** Ostinato: the kit this fighter is given for its next fights, as its tuning context names it (null: by weapons only). */
    default void kit(String name) {
    }

    /** Ostinato: the A/B traits this fighter fights its next fights with (ICombatWorld.traits; empty: the default fight). */
    default void traits(java.util.Set<String> traits) {
    }

    /** A fleet bot as a seat. */
    static ArenaSeat of(HeadlessFleetController fleet, HeadlessFleetController.ManagedBot bot) {
        return new ArenaSeat() {
            @Override
            public String name() {
                return bot.bot().username();
            }

            @Override
            public boolean ready() {
                HeadlessBot b = bot.bot();
                return b.state() == HeadlessBot.State.PLAY && b.playerLoaded() && !b.isDead();
            }

            @Override
            public int deaths() {
                return bot.bot().deaths();
            }

            @Override
            public void command(String line) {
                fleet.dispatchCommand(bot.id(), line, "arena", null);
            }

            @Override
            public java.util.Set<String> items() {
                HeadlessPlayer p = bot.bot().inventory().player();
                java.util.Set<String> out = new java.util.TreeSet<>();
                if (p == null) return out;
                net.minecraft.world.entity.player.Inventory inv = p.getInventory();
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    net.minecraft.world.item.ItemStack st = inv.getItem(i);
                    if (!st.isEmpty()) out.add(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem()).getPath());
                }
                return out;
            }

            @Override
            public void model(Object model) {
                bot.bot().setCombatModel(model);
            }

            @Override
            public void dataset(String tag) {
                baritone.api.Settings st = bot.context().settings();
                st.pvpDataset.value = tag != null;
                st.pvpDatasetTag.value = tag == null ? "" : tag;
            }

            @Override
            public void tuning(Object learner) {
                bot.bot().setFleetTuning((baritone.process.FleetSpsa) learner);
            }

            @Override
            public void kit(String name) {
                bot.bot().setKitLabel(name);
            }

            @Override
            public void traits(java.util.Set<String> traits) {
                bot.bot().setTraits(traits);
            }
        };
    }
}
