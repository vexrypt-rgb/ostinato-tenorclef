package adris.altoclef.swarm.survey;

import adris.altoclef.swarm.SwarmMessage;

/**
 * What one scout is asked to observe: the unknown chunks of one region ({@code todo}), plus optional
 * {@code priorityMask} chunks requested ahead of a construction/road corridor, and the grid so it can
 * report any chunk it happens to see. The leader sends the todo mask as it is at offer time, so work
 * that was half done before a scout dropped out is offered as only what remains.
 */
public record SurveyTask(String surveyId, int region, SurveyArea area, int side, long todo, long priorityMask) {

    public SurveyTask(String surveyId, int region, SurveyArea area, int side, long todo) {
        this(surveyId, region, area, side, todo, 0L);
    }

    public SurveyGrid grid() { return new SurveyGrid(area, side); }

    public SurveyTask withTodo(long newTodo) { return new SurveyTask(surveyId, region, area, side, newTodo, priorityMask & newTodo); }

    public SurveyTask withTodoAndPriority(long newTodo, long newPriority) {
        return new SurveyTask(surveyId, region, area, side, newTodo, newPriority & newTodo);
    }

    public void writeTo(SwarmMessage m) {
        m.put("kind", "survey").put("sv", surveyId).put("rg", region).put("dim", area.dimension())
                .put("area", area.encodeRect()).put("side", side).put("todo", Long.toHexString(todo));
        if (priorityMask != 0) m.put("prio", Long.toHexString(priorityMask));
    }

    /** @return null when the offer is not a well-formed survey offer. */
    public static SurveyTask from(SwarmMessage m) {
        try {
            String sv = m.get("sv");
            SurveyArea area = SurveyArea.decode(m.get("dim"), m.get("area"));
            if (sv == null || area == null) return null;
            int side = Integer.parseInt(m.get("side", "0"));
            int region = Integer.parseInt(m.get("rg", "-1"));
            SurveyGrid g = new SurveyGrid(area, side);
            if (region < 0 || region >= g.regionCount()) return null;
            long full = g.fullMask(region);
            long todo = Long.parseUnsignedLong(m.get("todo", "0"), 16) & full;
            String prioHex = m.get("prio");
            long prio = (prioHex == null || prioHex.isEmpty()) ? 0L : (Long.parseUnsignedLong(prioHex, 16) & full);
            return new SurveyTask(sv, region, area, side, todo, prio);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
