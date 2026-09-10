package DataModule.Input;

import EntityModule.Demand.Passenger;
import MainFunction.SmartSimLauncher;
import RoutingModule.Travel;
import RoutingModule.TravelPlan;
import Utils.SimUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.CollectionUtils;

import java.io.File;
import java.io.IOException;
import java.util.*;

/**
 * The type Demand input.
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023 /4/22 17:17
 */
public class DemandInput {

    public static int TAXI_PASSENGER_COUNT = 0;
    public static int PRIVATE_PASSENGER_COUNT = 0;
    public static int ALL_PASSENGER_COUNT = 0;

    public Map<Travel, Map<Integer, List<Passenger>>> loadDemand(String filePath, Properties config) {
        // These counters describe the current run; do not accumulate across iterations
        // executed in the same JVM.
        TAXI_PASSENGER_COUNT = 0;
        PRIVATE_PASSENGER_COUNT = 0;
        ALL_PASSENGER_COUNT = 0;
        ObjectMapper objectMapper = new ObjectMapper();
        File jsonFile = new File(filePath);

        // load json
        Map<Integer, List<List<Object>>> data = new HashMap<>();
        try {
            data = objectMapper.readValue(jsonFile, HashMap.class);
        } catch (IOException e) {
            e.printStackTrace();
        }

        Map<Integer, List<Passenger>> taxiPassengersByStartTime = new HashMap<>();
        Map<Integer, List<Passenger>> privatePassengersByStartTime = new HashMap<>();

        for (List<List<Object>> requests : new ArrayList<>(data.values())) {
            for (List<Object> request : requests) {

                Passenger passenger = createPassenger(request);
                int startTime = passenger.getStartTime();

                if (!CollectionUtils.isEmpty(passenger.getTravelPlans())) {
                    // check if passenger is private
                    if (passenger.getTravelPlans().get(0).getTravelPlan().get(0).equals(Travel.PRIVATE)) {
                        privatePassengersByStartTime
                                .computeIfAbsent(startTime, k -> new ArrayList<>())
                                .add(passenger);
                    } else if (passenger.getTravelPlans().get(0).getTravelPlan().get(0).equals(Travel.TAXI)) {
                        taxiPassengersByStartTime
                                .computeIfAbsent(startTime, k -> new ArrayList<>())
                                .add(passenger);
                    }

                    ALL_PASSENGER_COUNT += 1;
                }
            }
        }

        boolean sampleByPercentage = "on".equalsIgnoreCase(
                config.getProperty("simulation.sampleByPercentage", "off"));
        boolean loadAllTaxi = !sampleByPercentage
                && isAll(config.getProperty("simulation.taxiOrderSampleSize"));
        boolean loadAllPrivate = !sampleByPercentage
                && isAll(config.getProperty("simulation.privateOrderSampleSize"));

        if (loadAllTaxi && loadAllPrivate) {
            TAXI_PASSENGER_COUNT = taxiPassengersByStartTime.values().stream()
                    .mapToInt(List::size).sum();
            PRIVATE_PASSENGER_COUNT = privatePassengersByStartTime.values().stream()
                    .mapToInt(List::size).sum();
            Map<Travel, Map<Integer, List<Passenger>>> allPassengerByGroup = new HashMap<>();
            allPassengerByGroup.put(Travel.PRIVATE, privatePassengersByStartTime);
            allPassengerByGroup.put(Travel.TAXI, taxiPassengersByStartTime);
            printLoadedCounts();
            return allPassengerByGroup;
        }

        // Release the large raw JSON object graph before constructing sampling lists.
        data.clear();

        List<Map.Entry<Integer, Passenger>> taxiPassengersWithKeys = new ArrayList<>();
        for (Map.Entry<Integer, List<Passenger>> entry : taxiPassengersByStartTime.entrySet()) {
            Integer key = entry.getKey();
            for (Passenger passenger : entry.getValue()) {
                taxiPassengersWithKeys.add(new AbstractMap.SimpleEntry<>(key, passenger));
            }
        }
        List<Map.Entry<Integer, Passenger>> privatePassengersWithKeys = new ArrayList<>();
        for (Map.Entry<Integer, List<Passenger>> entry : privatePassengersByStartTime.entrySet()) {
            Integer key = entry.getKey();
            for (Passenger passenger : entry.getValue()) {
                privatePassengersWithKeys.add(new AbstractMap.SimpleEntry<>(key, passenger));
            }
        }

        // Shuffle and sample passengers
        Collections.shuffle(privatePassengersWithKeys,
                new Random(Integer.parseInt(config.getProperty("simulation.sampleSeed"))));
        Collections.shuffle(taxiPassengersWithKeys,
                new Random(Integer.parseInt(config.getProperty("simulation.sampleSeed"))));

        List<Map.Entry<Integer, Passenger>> sampledTaxiEntries;
        List<Map.Entry<Integer, Passenger>> sampledPrivateEntries;
        // Sample the first N passengers from each shuffled list
        if (sampleByPercentage) {
            int taxiSampleSize = (int) (0.01 * taxiPassengersWithKeys.size() * Double.parseDouble(
                    config.getProperty("simulation.taxiOrderSamplePercentage")));
            int privateSampleSize = (int) (0.01 * privatePassengersWithKeys.size() * Double.parseDouble(
                    config.getProperty("simulation.privateCarsSamplePercentage")));
            sampledTaxiEntries =
                    taxiPassengersWithKeys.subList(0, Math.min(taxiSampleSize, taxiPassengersWithKeys.size()));
            sampledPrivateEntries =
                    privatePassengersWithKeys.subList(0, Math.min(privateSampleSize, privatePassengersWithKeys.size()));
        } else {
            sampledTaxiEntries = taxiPassengersWithKeys
                    .subList(0, Math.min(
                            configuredSampleSize(config.getProperty("simulation.taxiOrderSampleSize"),
                                    taxiPassengersWithKeys.size()),
                            taxiPassengersWithKeys.size()));
            sampledPrivateEntries = privatePassengersWithKeys
                    .subList(0, Math.min(
                            configuredSampleSize(config.getProperty("simulation.privateOrderSampleSize"),
                                    privatePassengersWithKeys.size()),
                            privatePassengersWithKeys.size()));
        }


        // Reconstruct the map structure
        Map<Travel, Map<Integer, List<Passenger>>> sampledPassengerByGroup = new HashMap<>();
        Map<Integer, List<Passenger>> privatePassengers = new HashMap<>();
        Map<Integer, List<Passenger>> taxiPassengers = new HashMap<>();
        for (Map.Entry<Integer, Passenger> entry : sampledTaxiEntries) {
            taxiPassengers
                    .computeIfAbsent(entry.getKey(), k -> new ArrayList<>())
                    .add(entry.getValue());
            TAXI_PASSENGER_COUNT += 1;
        }
        for (Map.Entry<Integer, Passenger> entry : sampledPrivateEntries) {
            privatePassengers
                    .computeIfAbsent(entry.getKey(), k -> new ArrayList<>())
                    .add(entry.getValue());
            PRIVATE_PASSENGER_COUNT += 1;
        }

        sampledPassengerByGroup.put(Travel.PRIVATE, privatePassengers);
        sampledPassengerByGroup.put(Travel.TAXI, taxiPassengers);

        printLoadedCounts();
        return sampledPassengerByGroup;
    }

    private static boolean isAll(String value) {
        return value != null && "all".equalsIgnoreCase(value.trim());
    }

    private static int configuredSampleSize(String value, int available) {
        return isAll(value) ? available : Integer.parseInt(value);
    }

    private static void printLoadedCounts() {
        System.out.println("Available passenger records = " + ALL_PASSENGER_COUNT);
        System.out.println("Loaded passenger records = " +
                (TAXI_PASSENGER_COUNT + PRIVATE_PASSENGER_COUNT));
        System.out.println("Loaded private passenger records = " + PRIVATE_PASSENGER_COUNT);
        System.out.println("Loaded taxi passenger records = " + TAXI_PASSENGER_COUNT);
    }

    private static Passenger createPassenger(List<Object> request) {
        Passenger passenger = new Passenger();

        passenger.setPassengerId(SmartSimLauncher.passengerCount.getAndIncrement());
        passenger.setOrderId((Integer) request.get(0));
        passenger.setOriginId(Long.parseLong(String.valueOf(request.get(1))));
        passenger.setOriginLat((Double) request.get(2));
        passenger.setOriginLng((Double) request.get(3));
        passenger.setOriginRegionId(SimUtil.getSide(passenger.getOriginLat(), passenger.getOriginLng()));
        passenger.setDestId(Long.parseLong(String.valueOf(request.get(4))));
        passenger.setDestLat((Double) request.get(5));
        passenger.setDestLng((Double) request.get(6));
        passenger.setTripDistance(Double.parseDouble(String.valueOf(request.get(7))));
        passenger.setStartTime((Integer) request.get(8));
//        passenger.setOriginRegionId((Integer) request.get(9));
//        passenger.setDestRegionId((Integer) request.get(10));
        passenger.setItineraryNodeIdList(Collections.emptyList());
        if (request.get(9).equals("Private Vehicle")) {
            TravelPlan travelPlan = new TravelPlan();
            List<Travel> travels = new ArrayList<>();
            travels.add(Travel.PRIVATE);
            travelPlan.setTravelPrice(Collections.singletonList(10.0));
            travelPlan.setTravelPlan(travels);
            passenger.setTravelPlans(Arrays.asList(travelPlan));
        } else if (request.get(9).equals("Taxi")) {
            TravelPlan travelPlan = new TravelPlan();
            List<Travel> travels = new ArrayList<>();
            travels.add(Travel.TAXI);
            travelPlan.setTravelPrice(Collections.singletonList(10.0));
            travelPlan.setTravelPlan(travels);
            passenger.setTravelPlans(Arrays.asList(travelPlan));
        }
//        passenger.setItinerarySegmentDisList((List<Double>) request.get(12));
//        passenger.setTripTime((Integer) request.get(13));
//        passenger.setDesignedReward(Double.parseDouble(String.valueOf(request.get(14))));
//        passenger.setCancelProb(Double.parseDouble(String.valueOf(request.get(15))));
        return passenger;
    }
}
