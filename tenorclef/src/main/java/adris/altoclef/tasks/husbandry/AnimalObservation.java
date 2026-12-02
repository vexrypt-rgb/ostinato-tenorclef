package adris.altoclef.tasks.husbandry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure-Java client-visible observation of a live farm animal and a pen tick snapshot.
 * <p>
 * Uses strictly ordinary player-visible state: entity id/uuid, species, position, baby flag,
 * alive flag, custom-name flag, leash-holder visibility, loaded chunks, gate open state,
 * and player's own feed/lead/drop counts.
 */
public record AnimalObservation(int entityId,
                                UUID uuid,
                                AnimalSpecies species,
                                double x,
                                double y,
                                double z,
                                boolean baby,
                                boolean alive,
                                boolean named,
                                boolean leashedToPlayer,
                                boolean leashedToOther,
                                boolean insidePen) {

    public AnimalObservation {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(species, "species");
    }

    public boolean isAdult() {
        return alive && !baby;
    }

    public boolean isBaby() {
        return alive && baby;
    }

    /**
     * Protected animals must NEVER be culled: babies (calves/lambs/piglets/chicks),
     * custom-named animals, or leashed animals.
     */
    public boolean isProtected() {
        return baby || named || leashedToPlayer || leashedToOther;
    }

    /** True only when this animal is a live, unmarked, un-named, unleashed adult confirmed inside the pen. */
    public boolean isCullable() {
        return alive && !isProtected() && insidePen;
    }

    public double squaredDistanceTo(double px, double py, double pz) {
        double dx = x - px;
        double dy = y - py;
        double dz = z - pz;
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * Full client-visible observation of one designated pen for one tick.
     */
    public record PenObservation(long gameTick,
                                 boolean allChunksLoaded,
                                 boolean playerWithinObservationRange,
                                 boolean playerInsidePen,
                                 boolean hasGate,
                                 boolean gateOpen,
                                 int feedCount,
                                 int leadCount,
                                 int observedDropCount,
                                 List<AnimalObservation> containedAnimals,
                                 List<AnimalObservation> nearbyOutsideAnimals) {

        public PenObservation {
            containedAnimals = containedAnimals == null ? Collections.emptyList() : List.copyOf(containedAnimals);
            nearbyOutsideAnimals = nearbyOutsideAnimals == null ? Collections.emptyList() : List.copyOf(nearbyOutsideAnimals);
        }

        public int totalCount() {
            int n = 0;
            for (AnimalObservation a : containedAnimals) {
                if (a.alive()) n++;
            }
            return n;
        }

        public int adultCount() {
            int n = 0;
            for (AnimalObservation a : containedAnimals) {
                if (a.isAdult()) n++;
            }
            return n;
        }

        public int babyCount() {
            int n = 0;
            for (AnimalObservation a : containedAnimals) {
                if (a.isBaby()) n++;
            }
            return n;
        }

        public int namedAdultCount() {
            int n = 0;
            for (AnimalObservation a : containedAnimals) {
                if (a.isAdult() && a.named()) n++;
            }
            return n;
        }

        public int unmarkedAdultCount() {
            int n = 0;
            for (AnimalObservation a : containedAnimals) {
                if (a.isCullable()) n++;
            }
            return n;
        }

        public List<AnimalObservation> cullableAdults() {
            List<AnimalObservation> out = new ArrayList<>();
            for (AnimalObservation a : containedAnimals) {
                if (a.isCullable()) {
                    out.add(a);
                }
            }
            out.sort(Comparator.comparingInt(AnimalObservation::entityId));
            return out;
        }

        public AnimalObservation findContainedById(int entityId) {
            for (AnimalObservation a : containedAnimals) {
                if (a.alive() && a.entityId() == entityId) {
                    return a;
                }
            }
            return null;
        }

        public AnimalObservation findOutsideById(int entityId) {
            for (AnimalObservation a : nearbyOutsideAnimals) {
                if (a.alive() && a.entityId() == entityId) {
                    return a;
                }
            }
            return null;
        }

        public AnimalObservation findAnyById(int entityId) {
            AnimalObservation inside = findContainedById(entityId);
            return inside != null ? inside : findOutsideById(entityId);
        }

        public AnimalObservation findLeashedToPlayer() {
            for (AnimalObservation a : nearbyOutsideAnimals) {
                if (a.alive() && a.leashedToPlayer()) {
                    return a;
                }
            }
            for (AnimalObservation a : containedAnimals) {
                if (a.alive() && a.leashedToPlayer()) {
                    return a;
                }
            }
            return null;
        }
    }
}
