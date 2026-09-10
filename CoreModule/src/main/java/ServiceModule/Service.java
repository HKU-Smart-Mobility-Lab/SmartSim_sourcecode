package ServiceModule;

import EntityModule.Demand.Passenger;
import EntityModule.Transportation.Car;
import EntityModule.Transportation.PrivateCar;
import EntityModule.Transportation.Vehicle;
import MainFunction.Simulator;
import RoutingModule.MatchingValue;
import RoutingModule.ShortedPath;
import RoutingModule.Travel;
import RoutingModule.TravelPlan;
import Utils.SimUtil;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.*;
import java.util.stream.Collectors;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/8/30 21:51
 */
public class Service {
    private ShortedPath shortedPath = new ShortedPath();


    public Map<String, String> getRoutingActions(List<Package> leftPassengers) {
        return null;
    }

    public Map<Integer, TravelPlan> getPricingActions(Map<Integer, List<TravelPlan>> routingObservations) {

        Map<Integer, TravelPlan> priceActions = new HashMap<>();
        for (Map.Entry<Integer, List<TravelPlan>> entry : routingObservations.entrySet()) {
            double minPrice = Double.MAX_VALUE;
            entry.getValue().forEach(travelPlan -> {
                double totalPrice = SimUtil.calculateTravelPlanPrice(travelPlan);
                if (totalPrice < minPrice) {
                    priceActions.put(entry.getKey(), travelPlan);
                }
            });
        }
        return priceActions;
    }

    public Map<Integer, MatchingValue> getMatchingActions(
            Map<Integer, TravelPlan> routingObservations, Map<Integer, Passenger> passengerMap,
            List<Car> carList, Integer matchingRadius) {
        // Build both lists from the same ordered entries. Constructing them
        // independently from two HashMaps could pair a passenger with another
        // passenger's travel plan.
        List<Passenger> taxiPassengers = new ArrayList<>();
        List<TravelPlan> taxiTravelPlans = new ArrayList<>();
        List<Integer> orderedOrderIds = new ArrayList<>(routingObservations.keySet());
        Collections.sort(orderedOrderIds);
        for (Integer orderId : orderedOrderIds) {
            TravelPlan travelPlan = routingObservations.get(orderId);
            Passenger passenger = passengerMap.get(orderId);
            if (passenger != null && travelPlan != null
                    && travelPlan.getTravelPlan() != null
                    && travelPlan.getTravelPlan().contains(Travel.TAXI)) {
                taxiPassengers.add(passenger);
                taxiTravelPlans.add(travelPlan);
            }
        }
        return shortedPath.achieveMatchResByGridMatch(
                taxiPassengers, carList, taxiTravelPlans, matchingRadius);
    }


    public Map<String, String> getCruisingActions(Map<String, String> routingObservations) {
        return null;
    }
}
