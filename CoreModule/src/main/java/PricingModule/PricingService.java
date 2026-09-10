package PricingModule;
import EntityModule.Demand.Passenger;
import EntityModule.Facilities.LineCode;
import EntityModule.Facilities.StationCode;
import EntityModule.Transportation.TransportationMode;
import org.matsim.api.core.v01.network.Link;
import router.util.LeastCostPathCalculator;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.concurrent.atomic.LongAdder;

/**
 * Main pricing service that handles price calculations for different transportation modes
 */
public class PricingService {

    // Store the calculated prices for each passenger ID and transportation mode
    private Map<TransportationMode, Map<Integer, Double>> modePrices;

    private Map<TransportationMode, DoubleAdder> totalRevenueByMode;

    private Map<TransportationMode, LongAdder> fareCountByMode;

    private boolean storeIndividualPrices;

    // Strategy pattern - different pricing calculators for different modes
    private Map<TransportationMode, PricingCalculator> pricingCalculators;

    // Pricing calculators
    private TaxiPricingCalculator taxiPricingCalculator;
    private BusPricingCalculator busPricingCalculator;
    private MetroPricingCalculator metroPricingCalculator;

    // Private constructor prevents instantiation from other classes
    public PricingService(Properties config) {
        initializeService(config);
    }

    /**
     * Initialize or reset the service's data structures
     */
    private void initializeService(Properties config) {
        // TODO: read pricing related properties from config
        modePrices = new HashMap<>();
        totalRevenueByMode = new HashMap<>();
        fareCountByMode = new HashMap<>();
        storeIndividualPrices = Boolean.parseBoolean(
                config.getProperty("pricing.storeIndividualPrices", "true"));
        for (TransportationMode mode : TransportationMode.values()) {
            // Taxi route updates run concurrently; inner maps must tolerate
            // simultaneous fare writes from multiple matching workers.
            modePrices.put(mode, new ConcurrentHashMap<>());
            totalRevenueByMode.put(mode, new DoubleAdder());
            fareCountByMode.put(mode, new LongAdder());
        }
//        pricingCalculators = new HashMap<>();

        // Register pricing calculators for each transportation mode
//        pricingCalculators.put(TransportationMode.TAXI, new TaxiPricingCalculator());
//        pricingCalculators.put(TransportationMode.BUS, new BusPricingCalculator());
//        pricingCalculators.put(TransportationMode.METRO, new MetroPricingCalculator());
        taxiPricingCalculator = new TaxiPricingCalculator();
        busPricingCalculator = new BusPricingCalculator();
        metroPricingCalculator = new MetroPricingCalculator();
        // Add more modes as needed
    }

    /**
     * Calculate and store the price for a taxi trip
     *
     * @param passengerId ID of the passenger
     * @param deliveryPath The path for the delivery part of the trip
     * @return The calculated price
     */
    public double calculateTaxiPrice(int passengerId, LeastCostPathCalculator.Path deliveryPath) {
//        TaxiPricingCalculator calculator = (TaxiPricingCalculator) pricingCalculators.get(TransportationMode.TAXI);
        double price = taxiPricingCalculator.calculatePrice(deliveryPath);
        storePrice(TransportationMode.TAXI, passengerId, price);
        return price;
    }

    /**
     * Calculate and store the price for a bus trip
     *
     * @param passengerId ID of the passenger
     * @param startStation Start station ID
     * @param endStation End station ID
     * @return The calculated price
     */
    public double calculateBusPrice(int passengerId, String startStation, String endStation) {
//        BusPricingCalculator calculator = (BusPricingCalculator) pricingCalculators.get(TransportationMode.BUS);
        double price = busPricingCalculator.calculatePrice(startStation, endStation);
        storePrice(TransportationMode.BUS, passengerId, price);
        return price;
    }

    /**
     * Calculate and store the price for a metro trip
     *
     * @param passengerId ID of the passenger
     * @param startStation Start station ID
     * @param endStation End station ID
     * @return The calculated price
     */
    public double calculateMetroPrice(int passengerId, StationCode startStation, StationCode endStation) {
//        MetroPricingCalculator calculator = (MetroPricingCalculator) pricingCalculators.get(TransportationMode.METRO);
        double price = metroPricingCalculator.calculatePrice(startStation, endStation);
        storePrice(TransportationMode.METRO, passengerId, price);
        return price;
    }

    /**
     * Store the price for a passenger's trip using a specific transportation mode
     */
    private void storePrice(TransportationMode mode, int passengerId, double price) {
        totalRevenueByMode.get(mode).add(price);
        fareCountByMode.get(mode).increment();
        if (storeIndividualPrices) {
            modePrices.get(mode).put(passengerId, price);
        }
    }

    /**
     * Get the price for a passenger's trip using a specific transportation mode
     */
    public double getPrice(TransportationMode mode, int passengerId) {
        Map<Integer, Double> prices = modePrices.get(mode);
        if (prices == null) {
            return 0.0;
        }
        return prices.getOrDefault(passengerId, 0.0);
    }

    /**
     * Export all pricing data - useful for analysis after simulation
     * @return A copy of all pricing data organized by mode
     */
    public Map<TransportationMode, Map<Integer, Double>> exportAllPricingData() {
        // Create a deep copy to avoid external modification of our internal data
        Map<TransportationMode, Map<Integer, Double>> exportData = new HashMap<>();

        for (TransportationMode mode : modePrices.keySet()) {
            exportData.put(mode, new HashMap<>(modePrices.get(mode)));
        }

        return exportData;
    }

    public double getTotalRevenueByMode(TransportationMode mode) {
        DoubleAdder total = totalRevenueByMode.get(mode);
        return total == null ? 0.0 : total.sum();
    }

    public double getAverageFareByMode(TransportationMode mode) {
        double totalRevenue = getTotalRevenueByMode(mode);
        LongAdder count = fareCountByMode.get(mode);
        long passengerCount = count == null ? 0L : count.sum();
        return passengerCount == 0L ? 0.0 : totalRevenue / passengerCount;
    }
}
