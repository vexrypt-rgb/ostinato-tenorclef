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

package baritone.command.defaults;

import baritone.Baritone;
import baritone.api.IBaritone;
import baritone.api.command.Command;
import baritone.api.command.argument.IArgConsumer;
import baritone.api.command.exception.CommandException;
import baritone.api.command.exception.CommandInvalidStateException;
import baritone.api.selection.ISelection;
import baritone.behavior.RegionUpkeep;
import baritone.swarm.rts.RegionBaseline;
import baritone.swarm.rts.RoleOrder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Ostinato: region upkeep ({@code #baseline}).
 * Supports player-approved baselines, deliberate-edit protection, standing repair policies with cycle safety caps,
 * designated supply-chest withdrawal, scheduled background checks, and review-first diffs.
 * Owner-only: a baseline is what the player approved, so no roster member may change or apply one.
 */
public class BaselineCommand extends Command {

    private static final String USAGE = "baseline save <name> [x1,y1,z1:x2,y2,z2] | accept <name> <cells=..|box=..> | "
            + "exclude <name> <cells=..|box=..> | policy <name> [mode] [cap=N] [families=..] [supply=x,y,z|clear] [auto=on|off] [interval=Ns|Nt] [box=..|clear] | "
            + "supply <name> [x,y,z|clear] | watch <name> [on|off] | resume [name] | status [name] | check <name> | "
            + "repair <name> [cells=..|box=..|confirm] | stop | list";

    public BaselineCommand(IBaritone baritone) {
        super(baritone, "baseline");
    }

    @Override
    public void execute(String label, IArgConsumer args) throws CommandException {
        if (!(baritone instanceof Baritone b)) {
            throw new CommandInvalidStateException("baselines are not available");
        }
        String sub = args.hasAny() ? args.getString().toLowerCase(Locale.ROOT) : "list";
        RegionUpkeep up = new RegionUpkeep(b);
        try {
            switch (sub) {
                case "save" -> {
                    args.requireMin(1);
                    args.requireMax(2);
                    String name = args.getString();
                    int[] box = args.hasAny() ? RoleOrder.box(args.getString()) : selectedBox(b);
                    logDirect("baseline: " + up.save(name, box));
                }
                case "accept" -> {
                    args.requireMin(2);
                    String name = args.getString();
                    RegionUpkeep.Picks picks = picks(args, true);
                    logDirect("baseline: " + up.accept(name, picks));
                }
                case "exclude", "unmanage" -> {
                    args.requireMin(2);
                    String name = args.getString();
                    RegionUpkeep.Picks picks = picks(args, true);
                    logDirect("baseline: " + up.exclude(name, picks, "player"));
                }
                case "policy" -> {
                    args.requireMin(1);
                    String name = args.getString();
                    RegionUpkeep.PolicyPatch patch = parsePolicyArgs(args);
                    logDirect("baseline: " + up.configurePolicy(name, patch));
                }
                case "supply" -> {
                    args.requireMin(1);
                    args.requireMax(2);
                    String name = args.getString();
                    int[] chestPos = null;
                    boolean clear = false;
                    if (args.hasAny()) {
                        String tok = args.getString();
                        if ("clear".equalsIgnoreCase(tok) || "none".equalsIgnoreCase(tok)) {
                            clear = true;
                        } else {
                            String raw = tok.toLowerCase(Locale.ROOT).startsWith("chest=") ? tok.substring(6)
                                    : tok.toLowerCase(Locale.ROOT).startsWith("supply=") ? tok.substring(7) : tok;
                            chestPos = cell(raw);
                        }
                    }
                    logDirect("baseline: " + up.supply(name, chestPos, clear));
                }
                case "watch" -> {
                    args.requireMin(1);
                    args.requireMax(2);
                    String name = args.getString();
                    boolean enable = true;
                    if (args.hasAny()) {
                        String tok = args.getString().toLowerCase(Locale.ROOT);
                        if ("off".equals(tok) || "false".equals(tok) || "stop".equals(tok)) {
                            enable = false;
                        } else if (!"on".equals(tok) && !"true".equals(tok)) {
                            throw new CommandInvalidStateException("baseline watch <name> [on|off]");
                        }
                    }
                    logDirect("baseline: " + up.watch(name, enable));
                }
                case "resume" -> {
                    args.requireMax(1);
                    String name = args.hasAny() ? args.getString() : null;
                    logDirect("baseline: " + up.resume(name));
                }
                case "status" -> {
                    args.requireMax(1);
                    String name = args.hasAny() ? args.getString() : null;
                    logDirect("baseline: " + up.status(name));
                }
                case "check", "verify", "diff" -> {
                    args.requireExactly(1);
                    logDirect("baseline: " + up.checkText(args.getString()));
                }
                case "repair" -> {
                    args.requireMin(1);
                    String name = args.getString();
                    RepairArgs ra = parseRepairArgs(args);
                    logDirect("baseline: " + up.repair(name, ra.picks(), ra.confirm()));
                }
                case "stop" -> {
                    args.requireMax(0);
                    if (b.getRegionUpkeepBehavior() != null) {
                        b.getRegionUpkeepBehavior().stop();
                    }
                    b.getBlueprintBehavior().stop();
                    logDirect("baseline: stopping");
                }
                case "list" -> {
                    List<String> all = up.list();
                    logDirect("baseline: " + (all.isEmpty() ? "none saved" : String.join("\n  ", all)));
                }
                default -> throw new CommandInvalidStateException(USAGE);
            }
        } catch (IllegalArgumentException e) {
            throw new CommandInvalidStateException(e.getMessage());
        }
    }

    private record RepairArgs(RegionUpkeep.Picks picks, boolean confirm) {}

    private static RepairArgs parseRepairArgs(IArgConsumer args) throws CommandException {
        List<int[]> cells = new ArrayList<>();
        List<int[]> boxes = new ArrayList<>();
        boolean confirm = false;
        while (args.hasAny()) {
            String tok = args.getString();
            String low = tok.toLowerCase(Locale.ROOT);
            if (low.startsWith("cells=")) {
                for (String item : tok.substring(6).split(";")) {
                    if (!item.isBlank()) {
                        cells.add(cell(item));
                    }
                }
            } else if (low.startsWith("box=")) {
                boxes.add(RoleOrder.box(tok.substring(4)));
            } else if ("confirm".equals(low) || "force".equals(low)) {
                confirm = true;
            } else if (!"policy".equals(low)) {
                throw new CommandInvalidStateException("expected cells=x,y,z;..., box=x1,y1,z1:x2,y2,z2, policy, or confirm; got " + tok);
            }
        }
        return new RepairArgs(new RegionUpkeep.Picks(cells, boxes), confirm);
    }

    private static RegionUpkeep.PolicyPatch parsePolicyArgs(IArgConsumer args) throws CommandException {
        RegionBaseline.PolicyMode mode = null;
        Integer cap = null;
        List<String> families = null;
        int[] supplyChest = null;
        boolean clearSupply = false;
        Boolean autoUpkeep = null;
        Integer intervalTicks = null;
        List<int[]> zones = new ArrayList<>();
        boolean clear = false;

        while (args.hasAny()) {
            String tok = args.getString();
            String low = tok.toLowerCase(Locale.ROOT);
            if ("clear".equals(low)) {
                clear = true;
            } else if (low.startsWith("box=")) {
                zones.add(RoleOrder.box(tok.substring(4)));
            } else if (low.startsWith("mode=")) {
                mode = RegionBaseline.PolicyMode.parse(tok.substring(5));
            } else if (low.startsWith("cap=") || low.startsWith("max=")) {
                String val = tok.substring(tok.indexOf('=') + 1).trim();
                try {
                    cap = Integer.parseInt(val);
                } catch (NumberFormatException e) {
                    throw new CommandInvalidStateException("bad policy cap: " + val);
                }
            } else if (low.startsWith("families=") || low.startsWith("family=")) {
                String val = tok.substring(tok.indexOf('=') + 1).trim();
                families = new ArrayList<>();
                if (!"none".equalsIgnoreCase(val) && !"clear".equalsIgnoreCase(val)) {
                    for (String f : val.split(",")) {
                        if (!f.isBlank()) {
                            families.add(f.trim());
                        }
                    }
                }
            } else if (low.startsWith("supply=") || low.startsWith("chest=")) {
                String val = tok.substring(tok.indexOf('=') + 1).trim();
                if ("none".equalsIgnoreCase(val) || "clear".equalsIgnoreCase(val)) {
                    clearSupply = true;
                    supplyChest = null;
                } else {
                    supplyChest = cell(val);
                    clearSupply = false;
                }
            } else if (low.startsWith("auto=")) {
                String val = tok.substring(5).trim().toLowerCase(Locale.ROOT);
                if ("on".equals(val) || "true".equals(val)) {
                    autoUpkeep = Boolean.TRUE;
                } else if ("off".equals(val) || "false".equals(val)) {
                    autoUpkeep = Boolean.FALSE;
                } else {
                    throw new CommandInvalidStateException("expected auto=on or auto=off, got " + tok);
                }
            } else if (low.startsWith("interval=")) {
                intervalTicks = parseIntervalTicks(tok.substring(9).trim());
            } else {
                // Positional policy mode name (e.g. restore-missing-masonry)
                mode = RegionBaseline.PolicyMode.parse(tok);
            }
        }
        return new RegionUpkeep.PolicyPatch(mode, cap, families, supplyChest, clearSupply, autoUpkeep, intervalTicks, zones, clear);
    }

    private static int parseIntervalTicks(String raw) throws CommandInvalidStateException {
        String s = raw.toLowerCase(Locale.ROOT);
        try {
            if (s.endsWith("s")) {
                return Integer.parseInt(s.substring(0, s.length() - 1)) * 20;
            }
            if (s.endsWith("t")) {
                return Integer.parseInt(s.substring(0, s.length() - 1));
            }
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new CommandInvalidStateException("bad interval: " + raw + " (use e.g. interval=5s or interval=100t)");
        }
    }

    /** The only {@code #sel} selection, so a player can select a wall and then {@code #baseline save wall}. */
    private static int[] selectedBox(Baritone b) throws CommandInvalidStateException {
        ISelection[] sels = b.getSelectionManager().getSelections();
        if (sels.length != 1) {
            throw new CommandInvalidStateException(sels.length == 0
                    ? "baseline save <name> x1,y1,z1:x2,y2,z2 (or select the wall with #sel first)"
                    : "more than one #sel selection; pass the region as x1,y1,z1:x2,y2,z2");
        }
        var lo = sels[0].min();
        var hi = sels[0].max();
        return RoleOrder.box(lo.x + "," + lo.y + "," + lo.z + ":" + hi.x + "," + hi.y + "," + hi.z);
    }

    /** {@code cells=x,y,z;x,y,z} and {@code box=x1,y1,z1:x2,y2,z2} tokens, in any number. */
    static RegionUpkeep.Picks picks(IArgConsumer args, boolean required) throws CommandException {
        List<int[]> cells = new ArrayList<>();
        List<int[]> boxes = new ArrayList<>();
        while (args.hasAny()) {
            String tok = args.getString();
            String low = tok.toLowerCase(Locale.ROOT);
            if (low.startsWith("cells=")) {
                for (String item : tok.substring(6).split(";")) {
                    if (!item.isBlank()) {
                        cells.add(cell(item));
                    }
                }
            } else if (low.startsWith("box=")) {
                boxes.add(RoleOrder.box(tok.substring(4)));
            } else if (!"policy".equals(low)) { // "repair <name> policy": standing zones only, no extra selection
                throw new CommandInvalidStateException("expected cells=x,y,z;... or box=x1,y1,z1:x2,y2,z2, got " + tok);
            }
        }
        RegionUpkeep.Picks p = new RegionUpkeep.Picks(cells, boxes);
        if (required && p.isEmpty()) {
            throw new CommandInvalidStateException("pick cells=x,y,z;... or box=x1,y1,z1:x2,y2,z2");
        }
        return p;
    }

    private static int[] cell(String item) throws CommandInvalidStateException {
        String[] c = item.trim().split(",");
        if (c.length != 3) {
            throw new CommandInvalidStateException("bad cell coordinate: " + item.trim());
        }
        try {
            return new int[]{Integer.parseInt(c[0].trim()), Integer.parseInt(c[1].trim()), Integer.parseInt(c[2].trim())};
        } catch (NumberFormatException e) {
            throw new CommandInvalidStateException("bad cell coordinate: " + item.trim());
        }
    }

    @Override
    public Stream<String> tabComplete(String label, IArgConsumer args) {
        return args.hasExactlyOne()
                ? Stream.of("save", "accept", "exclude", "policy", "supply", "watch", "resume", "status", "check", "repair", "stop", "list")
                : Stream.empty();
    }

    @Override
    public String getShortDesc() {
        return "Keep a saved wall in its player-approved state: policies, supply chest restock, review surprises, restore damage";
    }

    @Override
    public List<String> getLongDesc() {
        return Arrays.asList(
                "Saves a bounded region of static masonry as a baseline tagged with this world and dimension, and keeps",
                "it repaired under explicit standing policies using client-visible state and an optional supply chest.",
                "",
                "Usage:",
                "> baseline save <name> [x1,y1,z1:x2,y2,z2] - snapshot the region (defaults to your #sel selection)",
                "> baseline accept <name> cells=x,y,z;... | box=... - approve the current state (a doorway) as intended",
                "> baseline exclude <name> cells=... | box=... - mark cells unmanaged: never compared or restored",
                "> baseline policy <name> [manual-review-only|restore-missing-masonry|restore-approved-families] [cap=16] [families=..] [supply=x,y,z|clear] [auto=on|off] [interval=5s] [box=..|clear]",
                "> baseline supply <name> [x,y,z | clear] - designate the supply chest for automatic material withdrawal",
                "> baseline watch <name> [on|off] - toggle scheduled background checks for this saved region",
                "> baseline resume [name] - clear cap/shortage pause and resume upkeep",
                "> baseline status [name] - inspect active upkeep phase, policy, and last deficit/pause state",
                "> baseline check <name> - what matches, needs review, would restore, materials needed, or is unknown",
                "> baseline repair <name> [cells=... | box=... | confirm] - restore authorized damage, withdrawing from supply chest if needed",
                "> baseline stop | list",
                "",
                "Containers, registered doorways, and out-of-policy edits are never silently overwritten."
        );
    }
}
