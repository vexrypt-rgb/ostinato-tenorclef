package adris.altoclef.swarm;

import adris.altoclef.swarm.spawnproof.SpawnProofTask;
import adris.altoclef.swarm.survey.CorridorBuildTask;
import adris.altoclef.swarm.survey.SurveyTask;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What an assignment is trying to achieve, and how the swarm checks it from evidence.
 * ACQUIRE is executed and verified end to end through the goal system (AcquireItemGoal on the agent).
 * SURVEY asks one scout to observe the unknown chunks of one bounded region of a marked area; the leader verifies it
 * against the merged chunk observations, not against the scout's word (see {@code SwarmCoordinator}).
 * CORRIDOR_BUILD asks a builder to construct a corridor/blueprint footprint incrementally as scouts verify its chunks.
 * SPAWN_PROOF asks one worker to light and settle-verify one non-overlapping sub-region of a base selection; the
 * leader verifies it from settled client block-light evidence and merges the verification report across bots.
 */
public final class Objective {
    public enum Kind { ACQUIRE, SURVEY, CORRIDOR_BUILD, SPAWN_PROOF }

    public final String item;
    public final int count;
    private final SurveyTask survey;
    private final CorridorBuildTask corridor;
    private final SpawnProofTask spawnProof;

    private Objective(String item, int count, SurveyTask survey, CorridorBuildTask corridor, SpawnProofTask spawnProof) {
        this.item = item;
        this.count = count;
        this.survey = survey;
        this.corridor = corridor;
        this.spawnProof = spawnProof;
    }

    public static Objective survey(SurveyTask task) {
        if (task == null) throw new IllegalArgumentException("survey task required");
        return new Objective("", 1, task, null, null);
    }

    public static Objective corridorBuild(CorridorBuildTask task) {
        if (task == null) throw new IllegalArgumentException("corridor build task required");
        return new Objective("", task.footprint().size(), null, task, null);
    }

    public static Objective spawnProof(SpawnProofTask task) {
        if (task == null) throw new IllegalArgumentException("spawn-proof task required");
        return new Objective("", Math.max(1, task.plannedTorchCount()), null, null, task);
    }

    public Kind kind() {
        if (survey != null) return Kind.SURVEY;
        if (corridor != null) return Kind.CORRIDOR_BUILD;
        if (spawnProof != null) return Kind.SPAWN_PROOF;
        return Kind.ACQUIRE;
    }

    public boolean isSurvey() { return survey != null; }
    public boolean isCorridor() { return corridor != null; }
    public boolean isSpawnProof() { return spawnProof != null; }
    /** The region this objective covers; null for non-SURVEY. */
    public SurveyTask survey() { return survey; }
    /** The corridor/blueprint build payload; null for non-CORRIDOR_BUILD. */
    public CorridorBuildTask corridor() { return corridor; }
    /** The sub-region spawn-proofing payload; null for non-SPAWN_PROOF. */
    public SpawnProofTask spawnProof() { return spawnProof; }

    public static Objective acquire(String item, int count) {
        if (item == null || item.isBlank()) throw new IllegalArgumentException("item required");
        return new Objective(item.trim().toLowerCase(Locale.ROOT), Math.max(1, count), null, null, null);
    }

    public String describe() {
        if (survey != null) return "survey " + survey.surveyId() + " region " + survey.region();
        if (corridor != null) return "corridor " + corridor.corridorId() + " (" + corridor.footprint().label() + ", " + corridor.footprint().size() + " chunks)";
        if (spawnProof != null) return "spawnproof " + spawnProof.jobId() + " region " + spawnProof.regionId() + " " + spawnProof.regionBox().describe();
        return "acquire " + item + " x" + count;
    }

    /** Capabilities usually needed for this objective; the submitter may override them on the Assignment. */
    public Set<Capability> defaultCapabilities() {
        Set<Capability> caps = EnumSet.noneOf(Capability.class);
        if (survey != null) {
            caps.add(Capability.CAN_SCOUT);
        } else if (corridor != null || spawnProof != null) {
            caps.add(Capability.CAN_BUILD);
        } else if (item.endsWith("_log") || item.endsWith("_ore") || item.contains("cobblestone") || item.equals("obsidian")
                || item.equals("coal") || item.equals("diamond")) {
            caps.add(Capability.CAN_MINE);
        } else if (item.equals("blaze_rod") || item.equals("ender_pearl") || item.equals("leather")
                || item.startsWith("cooked_") || item.equals("bone") || item.equals("string")) {
            caps.add(Capability.CAN_FIGHT);
        } else {
            caps.add(Capability.CAN_CRAFT);
        }
        return caps;
    }

    /** The swarm's own check of a SUCCEEDED report: the agent must have observed the full count. */
    public boolean verify(Map<String, String> evidence) {
        if (evidence == null || survey != null || corridor != null || spawnProof != null) return false; // verified by coordinator against structured evidence
        String have = evidence.get("have");
        if (have == null) return false;
        try {
            return Integer.parseInt(have) >= count;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
