package adris.altoclef.tasks.husbandry;

import java.util.Objects;

/**
 * Immutable assignment of one fenced pen managed by the recurring ranch role.
 */
public record RanchPenAssignment(String id,
                                 AnimalSpecies species,
                                 PenBounds pen,
                                 int targetAdults,
                                 int minFloor,
                                 int cullCap,
                                 boolean cullEnabled,
                                 int remainingLeadCount,
                                 HusbandryRequest.TransportMode transportMode) {

    public RanchPenAssignment {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(species, "species");
        Objects.requireNonNull(pen, "pen");
        if (id.isBlank()) {
            throw new IllegalArgumentException("pen id must not be blank");
        }
        if (targetAdults < 1) {
            throw new IllegalArgumentException("targetAdults must be >= 1, got " + targetAdults);
        }
        minFloor = Math.max(HusbandryRequest.MIN_BREEDING_STOCK, minFloor);
        cullCap = Math.max(minFloor, cullCap);
        remainingLeadCount = Math.max(0, remainingLeadCount);
        transportMode = remainingLeadCount > 0
                ? (transportMode == null || transportMode == HusbandryRequest.TransportMode.NONE
                ? HusbandryRequest.TransportMode.LEAD_ONLY : transportMode)
                : HusbandryRequest.TransportMode.NONE;
    }

    public RanchPenAssignment withRemainingLeadCount(int newRemaining) {
        return new RanchPenAssignment(id, species, pen, targetAdults, minFloor, cullCap, cullEnabled,
                Math.max(0, newRemaining), newRemaining > 0 ? transportMode : HusbandryRequest.TransportMode.NONE);
    }

    /** Builds the bounded recurring-visit {@link HusbandryRequest} for one ranch visit to this pen. */
    public HusbandryRequest toVisitRequest() {
        HusbandryRequest base;
        if (cullEnabled) {
            base = HusbandryRequest.maintain(species, cullCap, minFloor, remainingLeadCount, transportMode);
        } else if (remainingLeadCount > 0) {
            base = HusbandryRequest.transport(species, remainingLeadCount, transportMode);
        } else {
            base = HusbandryRequest.grow(species, targetAdults);
        }
        return base.asRecurringVisit();
    }

    public String describe() {
        return id + "(" + species.plural()
                + " target=" + targetAdults
                + (cullEnabled ? " cap=" + cullCap + " floor=" + minFloor : " nocull")
                + (remainingLeadCount > 0 ? " lead=" + remainingLeadCount : "")
                + " " + pen.describe() + ")";
    }
}
