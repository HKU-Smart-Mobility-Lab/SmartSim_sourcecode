package PricingModule;

/**
 * Interface for different pricing calculation strategies
 */
interface PricingCalculator {
    double calculatePrice(Object... parameters);
}
