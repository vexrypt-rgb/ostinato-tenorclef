package adris.altoclef.tasks.trading;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Compares merchants for a single order: classifies each surveyed merchant against the request and ranks
 * the eligible ones by total emerald cost. Stateless, pure Java (no Minecraft runtime dependency).
 * Per-offer matching, budget and input rules are delegated to {@link VillagerTradePolicy} so a merchant is
 * judged by exactly the rules that gate the final purchase.
 */
public final class MerchantSelectionPolicy {

    private MerchantSelectionPolicy() {
    }

    public enum Eligibility {
        /** In-stock exact offer within budget with all inputs owned: can be bought now. */
        BUYABLE,
        /** Exact offer within budget exists but has 0 uses left and the villager has workstation access. */
        SOLD_OUT_RESTOCKABLE,
        /** Exact offer within budget exists but is sold out and cannot be expected to restock. */
        SOLD_OUT_NO_RESTOCK,
        OVER_BUDGET,
        NO_MATCHING_OFFER,
        MISSING_INPUTS,
        INVENTORY_FULL,
        NOT_INSPECTED,
        UNREACHABLE,
        NO_TRADES
    }

    public record Assessment(MerchantRecord merchant,
                             Eligibility eligibility,
                             TradeOfferSnapshot offer,
                             int emeraldCost,
                             String detail) {
        public boolean isBuyable() {
            return eligibility == Eligibility.BUYABLE;
        }

        public boolean isEligible() {
            return eligibility == Eligibility.BUYABLE || eligibility == Eligibility.SOLD_OUT_RESTOCKABLE;
        }

        /** Compact "label: reason" used in exhaustion reports. */
        public String describe() {
            return merchant.label() + ": " + detail;
        }
    }

    public static Assessment assess(VillagerTradeRequest request,
                                    MerchantRecord merchant,
                                    TradeInventorySnapshot inventory,
                                    int emeraldsSpentSoFar) {
        if (merchant.isUnreachable()) {
            return new Assessment(merchant, Eligibility.UNREACHABLE, null, -1,
                    "unreachable (" + merchant.unreachableReason() + ")");
        }
        if (merchant.hasNoTradeProfession()) {
            return new Assessment(merchant, Eligibility.NO_TRADES, null, -1,
                    "no trades (" + merchant.profession() + ")");
        }
        if (!merchant.isInspected()) {
            return new Assessment(merchant, Eligibility.NOT_INSPECTED, null, -1, "not inspected");
        }

        int remaining = request.hasEmeraldCap()
                ? Math.max(0, request.maxEmeralds() - Math.max(0, emeraldsSpentSoFar))
                : Integer.MAX_VALUE;

        List<TradeOfferSnapshot> matching = new ArrayList<>();
        for (TradeOfferSnapshot offer : merchant.offers()) {
            if (offer != null && VillagerTradePolicy.matchesTargetOutput(
                    request, offer.outputItemId(), offer.outputCount(), offer.outputEnchantments())) {
                matching.add(offer);
            }
        }
        if (matching.isEmpty()) {
            return new Assessment(merchant, Eligibility.NO_MATCHING_OFFER, null, -1,
                    "no offer for " + request.describeTarget() + " (" + merchant.offers().size() + " offers)");
        }

        boolean anyInStockWithinBudget = false;
        TradeOfferSnapshot cheapestSoldOutWithinBudget = null;
        int cheapestAny = Integer.MAX_VALUE;
        for (TradeOfferSnapshot offer : matching) {
            int cost = offer.emeraldCost();
            cheapestAny = Math.min(cheapestAny, cost);
            if (cost > remaining) {
                continue;
            }
            if (offer.hasRemainingUses()) {
                anyInStockWithinBudget = true;
            } else if (cheapestSoldOutWithinBudget == null || cost < cheapestSoldOutWithinBudget.emeraldCost()) {
                cheapestSoldOutWithinBudget = offer;
            }
        }

        if (anyInStockWithinBudget) {
            VillagerTradePolicy.OfferEvaluation eval =
                    VillagerTradePolicy.evaluateOffers(request, matching, inventory, emeraldsSpentSoFar);
            return switch (eval.decision()) {
                case SELECT_OFFER -> new Assessment(merchant, Eligibility.BUYABLE, eval.selectedOffer(),
                        eval.selectedOffer().emeraldCost(),
                        "buyable at " + eval.selectedOffer().emeraldCost() + " emeralds");
                case MISSING_INPUTS -> new Assessment(merchant, Eligibility.MISSING_INPUTS, null,
                        eval.cheapestSeenEmeraldCost(), eval.detail());
                case INVENTORY_FULL -> new Assessment(merchant, Eligibility.INVENTORY_FULL, null,
                        eval.cheapestSeenEmeraldCost(), eval.detail());
                default -> new Assessment(merchant, Eligibility.NO_MATCHING_OFFER, null, -1, eval.detail());
            };
        }

        if (cheapestSoldOutWithinBudget != null) {
            int cost = cheapestSoldOutWithinBudget.emeraldCost();
            if (merchant.hasWorkstationAccess() && !merchant.isRestockExpired()) {
                return new Assessment(merchant, Eligibility.SOLD_OUT_RESTOCKABLE, cheapestSoldOutWithinBudget, cost,
                        "sold out at " + cost + " emeralds (restock expected)");
            }
            return new Assessment(merchant, Eligibility.SOLD_OUT_NO_RESTOCK, cheapestSoldOutWithinBudget, cost,
                    merchant.isRestockExpired()
                            ? "sold out at " + cost + " emeralds (restock wait expired)"
                            : "sold out at " + cost + " emeralds (no workstation access to restock)");
        }

        return new Assessment(merchant, Eligibility.OVER_BUDGET, null, cheapestAny,
                "over budget: cheapest matching offer is " + cheapestAny + " emeralds (cap="
                        + request.maxEmeralds() + ", spent=" + emeraldsSpentSoFar + ", remaining=" + remaining + ")");
    }

    /**
     * Eligible merchants ordered best-first: lowest emerald cost, then in-stock before sold-out at equal cost,
     * then nearest, then id (stable). Sold-out merchants are only eligible when {@code allowRestockWait}.
     */
    public static List<Assessment> rankEligible(VillagerTradeRequest request,
                                                List<MerchantRecord> merchants,
                                                TradeInventorySnapshot inventory,
                                                int emeraldsSpentSoFar,
                                                boolean allowRestockWait) {
        List<Assessment> eligible = new ArrayList<>();
        for (MerchantRecord merchant : merchants) {
            Assessment a = assess(request, merchant, inventory, emeraldsSpentSoFar);
            if (a.isBuyable() || (allowRestockWait && a.eligibility() == Eligibility.SOLD_OUT_RESTOCKABLE)) {
                eligible.add(a);
            }
        }
        eligible.sort(Comparator.<Assessment>comparingInt(Assessment::emeraldCost)
                .thenComparingInt(a -> a.isBuyable() ? 0 : 1)
                .thenComparingDouble(a -> a.merchant().distance())
                .thenComparing(a -> a.merchant().id()));
        return eligible;
    }
}
