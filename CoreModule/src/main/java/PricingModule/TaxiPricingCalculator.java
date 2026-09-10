package PricingModule;


import router.util.LeastCostPathCalculator;
import org.matsim.api.core.v01.network.Link;

/**
 * Taxi pricing calculator
 */
class TaxiPricingCalculator implements PricingCalculator {

    // Constants for taxi pricing - Hong Kong Urban Taxi fare structure
    private static final double BASE_FARE = 29.0;           // Base fare for first 2km (HK$)
    private static final double TIER1_RATE = 2.1;           // Rate per 200m until fare reaches HK$102.5
    private static final double TIER2_RATE = 1.4;           // Rate per 200m after fare reaches HK$102.5
    private static final double TIER_THRESHOLD = 102.5;     // Fare threshold where rate changes (HK$)
    private static final double BASE_DISTANCE = 2000.0;     // Base distance covered by base fare (meters)
    private static final double DISTANCE_UNIT = 200.0;      // Distance unit for incremental fare (meters)

    @Override
    public double calculatePrice(Object... parameters) {
        if (parameters.length == 0 || !(parameters[0] instanceof LeastCostPathCalculator.Path)) {
            throw new IllegalArgumentException("Taxi pricing requires a delivery path");
        }

        LeastCostPathCalculator.Path deliveryPath = (LeastCostPathCalculator.Path) parameters[0];
        double totalDistance = calculateTotalDistance(deliveryPath);

        // Placeholder for taxi pricing rule - will be implemented with actual rules
        return calculateTaxiPrice(totalDistance);
    }

    /**
     * Calculate the total distance from a path
     */
    private double calculateTotalDistance(LeastCostPathCalculator.Path path) {
        return path.links.stream()
                .mapToDouble(Link::getLength)
                .sum();
    }

    /**
     * Calculate taxi price based on distance
     * This will be updated with the actual taxi pricing rule
     */
    private double calculateTaxiPrice(double distanceInMeters) {
        // First 2km or any part thereof
        if (distanceInMeters <= BASE_DISTANCE) {
            return BASE_FARE;
        }

        // Calculate remaining distance beyond base distance
        double remainingDistance = distanceInMeters - BASE_DISTANCE;

        // Calculate number of 200m increments (rounded up for partial units)
        int units = (int) Math.ceil(remainingDistance / DISTANCE_UNIT);

        // Calculate initial fare at tier 1 rate
        double fare = BASE_FARE;

        // Calculate how many units we can add at tier 1 rate before reaching threshold
        int tier1MaxUnits = (int) Math.ceil((TIER_THRESHOLD - BASE_FARE) / TIER1_RATE);

        if (units <= tier1MaxUnits) {
            // All remaining distance is charged at tier 1 rate
            fare += units * TIER1_RATE;
        } else {
            // Some distance at tier 1 rate, some at tier 2 rate
            fare += tier1MaxUnits * TIER1_RATE;
            fare += (units - tier1MaxUnits) * TIER2_RATE;
        }

        return fare;
    }
}