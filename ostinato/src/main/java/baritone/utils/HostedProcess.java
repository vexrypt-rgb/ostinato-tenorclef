/*
 * Ostinato: new file. The base of a process that runs on any host (the client's Baritone or a headless bot), unlike
 * BaritoneProcessHelper, which takes the concrete client class and implements Helper (whose static
 * Minecraft.getInstance() is no business of a headless JVM).
 */
package baritone.utils;

import baritone.api.IBaritone;
import baritone.api.process.IBaritoneProcess;
import baritone.api.utils.IPlayerContext;

public abstract class HostedProcess implements IBaritoneProcess {

    protected final IBaritone baritone;
    protected final IPlayerContext ctx;

    protected HostedProcess(IBaritone baritone) {
        this.baritone = baritone;
        this.ctx = baritone.getPlayerContext();
    }

    @Override
    public boolean isTemporary() {
        return false;
    }
}
