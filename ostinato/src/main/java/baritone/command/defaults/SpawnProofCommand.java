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

import baritone.api.IBaritone;
import baritone.api.command.Command;
import baritone.api.command.argument.IArgConsumer;
import baritone.api.command.exception.CommandException;
import baritone.api.command.exception.CommandInvalidStateException;
import baritone.api.process.ISpawnProofProcess;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Ostinato: {@code #spawnproof} finds the dark floor in the selection where an ordinary hostile could spawn, lights it
 * with torches placed only inside the selection, and reports what it could and could not verify.
 * <ul>
 *     <li>{@code #spawnproof survey} - read-only: classify the selection and plan torches, no edits</li>
 *     <li>{@code #spawnproof light} - place torches, wait for the light to settle, reread, report</li>
 *     <li>{@code #spawnproof report} - the latest report</li>
 *     <li>{@code #spawnproof status} / {@code cancel}</li>
 * </ul>
 */
public class SpawnProofCommand extends Command {

    private static final List<String> SUBCOMMANDS = List.of("survey", "light", "report", "status", "cancel", "stop");

    public SpawnProofCommand(IBaritone baritone) {
        super(baritone, "spawnproof");
    }

    @Override
    public void execute(String label, IArgConsumer args) throws CommandException {
        ISpawnProofProcess proc = baritone.getSpawnProofProcess();
        if (proc == null) {
            throw new CommandInvalidStateException("Spawn-proof process is not available");
        }
        String sub = args.hasAny() ? args.getString().toLowerCase(Locale.ROOT) : "status";
        String out;
        switch (sub) {
            case "survey", "plan", "check" -> out = proc.survey();
            case "light", "run", "go" -> out = proc.light();
            case "report" -> out = proc.report();
            case "status" -> out = proc.status();
            case "cancel", "stop" -> out = proc.cancel();
            default -> throw new CommandInvalidStateException("spawnproof survey | light | report | status | cancel");
        }
        if (out != null && !out.isEmpty()) {
            for (String line : out.split("\n")) {
                logDirect(line);
            }
        }
    }

    @Override
    public Stream<String> tabComplete(String label, IArgConsumer args) throws CommandException {
        if (!args.hasExactlyOne()) return Stream.empty();
        String pre = args.peekString().toLowerCase(Locale.ROOT);
        return SUBCOMMANDS.stream().filter(s -> s.startsWith(pre));
    }

    @Override
    public String getShortDesc() {
        return "Light the dark spawnable floor in the selection and report what was verified";
    }

    @Override
    public List<String> getLongDesc() {
        return Arrays.asList(
                "Finds the floor in your single #sel region where an ordinary hostile (zombie, skeleton, creeper,",
                "spider...) could spawn in the dark, places torches only inside the region, waits for the client light",
                "to settle, rereads it, and reports verified-safe, still-dark, unreachable and unknown cells.",
                "Stand on a walkable cell inside the region first. Scope: ordinary darkness-based hostile ground spawns on",
                "Minecraft 26.3. It does NOT certify safety from spawners, slimes or special-rule mobs.",
                "",
                "Usage:",
                "> spawnproof survey - read-only survey and torch plan",
                "> spawnproof light - place torches, verify, report",
                "> spawnproof report - show the latest report",
                "> spawnproof status - progress",
                "> spawnproof cancel - stop and release guards"
        );
    }
}
