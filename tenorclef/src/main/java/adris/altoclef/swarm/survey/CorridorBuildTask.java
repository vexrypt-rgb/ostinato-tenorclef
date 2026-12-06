package adris.altoclef.swarm.survey;

import adris.altoclef.swarm.SwarmMessage;

/**
 * Builder-side payload for a construction-integrated corridor/blueprint assignment.
 * Carries the ordered chunk footprint and optional build specification (e.g. {@code @road} args).
 * Verified chunk unlocks arrive incrementally from the leader as scouts observe the footprint.
 */
public record CorridorBuildTask(
        String corridorId,
        String surveyId,
        CorridorFootprint footprint,
        String buildSpec) {

    public void writeTo(SwarmMessage m) {
        m.put("kind", "corridor")
                .put("cor", corridorId)
                .put("sv", surveyId)
                .put("dim", footprint.dimension())
                .put("lbl", footprint.label())
                .put("ch", footprint.encodeChunks());
        if (buildSpec != null && !buildSpec.isEmpty()) m.put("spec", buildSpec);
    }

    public static CorridorBuildTask from(SwarmMessage m) {
        String cor = m.get("cor");
        String sv = m.get("sv");
        CorridorFootprint fp = CorridorFootprint.decodeChunks(m.get("dim"), m.get("lbl", "corridor"), m.get("ch"));
        if (cor == null || sv == null || fp == null) return null;
        return new CorridorBuildTask(cor, sv, fp, m.get("spec", ""));
    }
}
