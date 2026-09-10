package PricingModule;

/**
 * Bus pricing calculator
 */
class BusPricingCalculator implements PricingCalculator {

    @Override
    public double calculatePrice(Object... parameters) {
        if (parameters.length < 2 || !(parameters[0] instanceof String) || !(parameters[1] instanceof String)) {
            throw new IllegalArgumentException("Bus pricing requires start and end stations");
        }

        String startStation = (String) parameters[0];
        String endStation = (String) parameters[1];

        // Placeholder for bus pricing rule - will be implemented with actual rules
        return calculateBusPrice(startStation, endStation);
    }

    /**
     * Calculate bus price based on start and end stations
     * This will be updated with the actual bus pricing rule
     */
    private double calculateBusPrice(String startStation, String endStation) {
        // Define your minimum and maximum price range
        double minPrice = 3.10;
        double maxPrice = 60.70;

        // Generate random price within the range
        double randomPrice = minPrice + (Math.random() * (maxPrice - minPrice));

        // Round to 1 decimal places for currency
        return Math.round(randomPrice * 10.0) / 10.0;
    }
}