package PricingModule;

import EntityModule.Facilities.LineCode;
import EntityModule.Facilities.StationCode;

/**
 * Metro pricing calculator
 */
class MetroPricingCalculator implements PricingCalculator {

    @Override
    public double calculatePrice(Object... parameters) {
        if (parameters.length < 2 || !(parameters[0] instanceof StationCode) || !(parameters[1] instanceof StationCode)) {
            throw new IllegalArgumentException("Metro pricing requires start and end stations' LineCodes");
        }

        StationCode startStation = (StationCode) parameters[0];
        StationCode endStation = (StationCode) parameters[1];

        // Placeholder for metro pricing rule - will be implemented with actual rules
        return calculateMetroPrice(startStation, endStation);
    }

    /**
     * Calculate metro price based on start and end stations
     * This will be updated with the actual metro pricing rule
     */
    private double calculateMetroPrice(StationCode startStation, StationCode endStation) {
        // Placeholder - will be replaced with actual pricing rule
        // Define your minimum and maximum price range
        double minPrice = 4.90;
        double maxPrice = 52.20;

        // Generate random price within the range
        double randomPrice = minPrice + (Math.random() * (maxPrice - minPrice));

        // Round to 1 decimal places for currency
        return Math.round(randomPrice * 10.0) / 10.0;
    }
}