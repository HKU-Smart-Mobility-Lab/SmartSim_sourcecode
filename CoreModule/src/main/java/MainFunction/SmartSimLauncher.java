package MainFunction;

import DataModule.Input.DemandInput;
import EntityModule.Demand.Passenger;
import EntityModule.Demand.TravelRecord;
import EntityModule.Facilities.*;
import EntityModule.Transportation.*;
import PricingModule.PricingService;
import RoutingModule.MatchingValue;
import RoutingModule.TravelPlan;
import ServiceModule.Service;
import Utils.EmissionCalculator;
import Utils.SimUtil;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import com.google.gson.JsonSerializationContext;
import java.lang.reflect.Type;
import lombok.Getter;
import lombok.Setter;


import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import static java.time.LocalTime.now;

@Getter
@Setter
public class SmartSimLauncher {

    public static AtomicInteger passengerCount;

    // current simulation progress
    public int currentSimulationProgress;

    private Simulator simulator;

    private Service service;

    private MTRNetwork mtrNetwork;

    private BusNetwork busNetwork;

    private PricingService pricingService;

    private Properties config;

    private static int currentIteration;

    // fields for statistics time window control
    private double timeWindowSize;
    private int currentTimeWindow = 0;
    private double nextTimeWindowThreshold;

    // fields for transit waiting and boarding time statistics
//    private long transitTotalWaitingTime = 0;
//    private long transitTotalOnBoardTime = 0;
//    private int finishedTransitPassengerCount = 0;
    private long totalBusWaitingTime = 0;
    private long totalBusOnBoardTime = 0;
    private int finishedBusPassengerCount = 0;
    private long totalMTRWaitingTime = 0;
    private long totalMTROnBoardTime = 0;
    private int finishedMTRPassengerCount = 0;

    // counters for taxi status times
    private List<Double> occupancyRates = new ArrayList<>();
    private List<Integer> busCrowdednessLevels = new ArrayList<>();
    private List<Integer> mtrCrowdednessLevels = new ArrayList<>();

    // Thresholds for crowdedness categorization
    private final double LIGHT_THRESHOLD = 0.3;    // Below this is "light"
    private final double HEAVY_THRESHOLD = 0.7;   // Above this is "heavy", between is "medium"

    // Accumulators for bus/mtr crowdedness calculations
    private int busVehicleCountTotal = 0;
    private double busOccupancyRateSum = 0.0;
    private int mtrVehicleCountTotal = 0;
    private double mtrOccupancyRateSum = 0.0;

    private AtomicInteger deliveryTimeTotal = new AtomicInteger(0); // delivery time
    private AtomicInteger pickupTimeTotal = new AtomicInteger(0); // pickup time
    private AtomicInteger emptyTimeTotal = new AtomicInteger(0); // empty time
    private AtomicInteger offlineTimeTotal = new AtomicInteger(0); // offline time

    // Lists to store passenger counts for each mode by time window
    private List<Integer> taxiPassengerCounts = new ArrayList<>();
    private List<Integer> busPassengerCounts = new ArrayList<>();
    private List<Integer> mtrPassengerCounts = new ArrayList<>();
    private List<Integer> privateCarPassengerCounts = new ArrayList<>();

    // Accumulators for current time window
    private int currentTaxiPassengers = 0;
    private int currentBusPassengers = 0;
    private int currentMtrPassengers = 0;
    private int currentPrivateCarPassengers = 0;

    // Lists to store station waiting passenger counts
    private List<Integer> metroStationWaitingCounts = new ArrayList<>();
    private List<Integer> busStationWaitingCounts = new ArrayList<>();

    private EmissionCalculator emissionCalculator;
    private String emissionDataFile;

    // user's working directory
    public String projectRootPath;

    public SmartSimLauncher(String projectRootPath) {
        this.projectRootPath = projectRootPath;
    }

    public Properties loadConfig() throws IOException {
        // 如果用户指定了目录，使用之；否则使用默认工作目录
        String root = (projectRootPath != null && !projectRootPath.isEmpty())
                        ? projectRootPath
                        : System.getProperty("user.dir");
        System.out.println("working root directory: " + root);
        String fileName = "config.properties";
        String filePath = root + File.separator + fileName;
        InputStream inputStream = new FileInputStream(filePath);
//        BufferedReader bufferedReader = new BufferedReader(new FileReader(filePath));
        BufferedReader bufferedReader = new BufferedReader(new InputStreamReader(inputStream));
        Properties props = new Properties();
        props.load(bufferedReader);
        return props;
    }

    public void setConfigProperties(Properties config) {
        this.config = config;
    }

    private void countCurrentDeltaVehicleStatusesParallel() {
        List<Car> vehicles = simulator.vehicles;

        // Only use parallelism for larger vehicle counts
        if (vehicles.size() > 1000) {
            // Use parallel processing with thread-safe counters
            vehicles.parallelStream().forEach(car -> {
                VehicleStatus status = car.getVehicleStatus();

                switch (status) {
                    case DELIVERY:
                        deliveryTimeTotal.incrementAndGet();
                        break;
                    case PICKUP:
                        pickupTimeTotal.incrementAndGet();
                        break;
                    case CRUISING:
                    case EMPTY:
                        emptyTimeTotal.incrementAndGet();
                        break;
                    case OFFLINE:
                    case PARKING:
                    case CHARGING:
                        offlineTimeTotal.incrementAndGet();
                        break;
                }
            });
        } else {
            // For smaller lists, sequential processing may be faster due to less overhead
            for (Car car : vehicles) {
                VehicleStatus status = car.getVehicleStatus();

                switch (status) {
                    case DELIVERY:
                        deliveryTimeTotal.incrementAndGet();
                        break;
                    case PICKUP:
                        pickupTimeTotal.incrementAndGet();
                        break;
                    case CRUISING:
                    case EMPTY:
                        emptyTimeTotal.incrementAndGet();
                        break;
                    case OFFLINE:
                    case PARKING:
                    case CHARGING:
                        offlineTimeTotal.incrementAndGet();
                        break;
                }
            }
        }
    }

    private void calculateAndRecordOccupancy() {
        int deliveryTime = deliveryTimeTotal.get();
        int pickupTime = pickupTimeTotal.get();
        int emptyTime = emptyTimeTotal.get();

        int totalActiveTime = deliveryTime + pickupTime + emptyTime;
        double occupancyRate = 0.0;

        if (totalActiveTime > 0) {
            // Occupancy = Revenue Time (DELIVERY) / Total Active Time
            occupancyRate = (double) deliveryTime / totalActiveTime;
        }

        // Add the occupancy rate to our list
        occupancyRates.add(occupancyRate);
    }

    // Calculate bus occupancy for current time step
    private void calculateBusOccupancy() {
        Map<String, ArrayDeque<Bus>> runningBuses = busNetwork.getRunningBuses();

        // Process all buses across all routes
        for (Map.Entry<String, ArrayDeque<Bus>> routeEntry : runningBuses.entrySet()) {
            for (Bus bus : routeEntry.getValue()) {
                int capacity = bus.getCapacity();
                int passengerCount = bus.getPassengerOnBoardSize();

                double occupancyRate = (double) passengerCount / capacity;
                busOccupancyRateSum += occupancyRate;
                busVehicleCountTotal++;
            }
        }
    }

    // Calculate MTR occupancy for current time step
    private void calculateMTROccupancy() {
        Map<LineCode, Map<StationCode, ArrayDeque<MTRTrain>>> runningTrains = mtrNetwork.getRunningTrains();

        // Process all trains across all lines and stations
        for (Map.Entry<LineCode, Map<StationCode, ArrayDeque<MTRTrain>>> lineEntry : runningTrains.entrySet()) {
            for (Map.Entry<StationCode, ArrayDeque<MTRTrain>> stationEntry : lineEntry.getValue().entrySet()) {
                for (MTRTrain train : stationEntry.getValue()) {
                    int capacity = train.getCapacity();
                    int passengerCount = train.getPassengerOnBoardSize();

                    double occupancyRate = (double) passengerCount / capacity;
                    mtrOccupancyRateSum += occupancyRate;
                    mtrVehicleCountTotal++;
                }
            }
        }
    }

    private void calculateCurrentDeltaTransitOccupancy() {
        calculateBusOccupancy();
        calculateMTROccupancy();
    }

    // Calculate and store bus crowdedness level for current time window
    private void calculateAndStoreBusCrowdedness() {
        Integer crowdednessLevel = 1; // default

        if (busVehicleCountTotal > 0) {
            double averageOccupancy = busOccupancyRateSum / busVehicleCountTotal;

            if (averageOccupancy >= HEAVY_THRESHOLD) {
                crowdednessLevel = 3;
            } else if (averageOccupancy >= LIGHT_THRESHOLD) {
                crowdednessLevel = 2;
            }
        }

        busCrowdednessLevels.add(crowdednessLevel);
    }

    // Calculate and store MTR crowdedness level for current time window
    private void calculateAndStoreMTRCrowdedness() {
        Integer crowdednessLevel = 1; // default

        if (mtrVehicleCountTotal > 0) {
            double averageOccupancy = mtrOccupancyRateSum / mtrVehicleCountTotal;

            if (averageOccupancy >= HEAVY_THRESHOLD) {
                crowdednessLevel = 3;
            } else if (averageOccupancy >= LIGHT_THRESHOLD) {
                crowdednessLevel = 2;
            }
        }

        mtrCrowdednessLevels.add(crowdednessLevel);
    }

    // Calculate and store crowdedness levels for both bus and metro
    private void calculateAndStoreTransitCrowdedness() {
        calculateAndStoreBusCrowdedness();
        calculateAndStoreMTRCrowdedness();
    }

    // Update passenger counts in each simulation step
    private void countCurrentDeltaPassengerModeChoice(int newTaxiPassengers,
                                                      int newBusPassengers,
                                                      int newMtrPassengers,
                                                      int newPrivateCarPassengers) {
        // Add the current round's new passengers to our accumulators
        // Replace these variable names with your actual implementation
        currentTaxiPassengers += newTaxiPassengers;
        currentBusPassengers += newBusPassengers;
        currentMtrPassengers += newMtrPassengers;
        currentPrivateCarPassengers += newPrivateCarPassengers;
    }

    // Store passenger counts at end of time window
    private void storePassengerModeChoiceCounts() {
        taxiPassengerCounts.add(currentTaxiPassengers);
        busPassengerCounts.add(currentBusPassengers);
        mtrPassengerCounts.add(currentMtrPassengers);
        privateCarPassengerCounts.add(currentPrivateCarPassengers);
    }

    // Reset all statistics counters for the next time window
    private void resetStatisticsCounters() {
        // Reset taxi status counters
        deliveryTimeTotal.set(0);
        pickupTimeTotal.set(0);
        emptyTimeTotal.set(0);
        offlineTimeTotal.set(0);

        // Reset bus/MTR counters
        busVehicleCountTotal = 0;
        busOccupancyRateSum = 0.0;
        mtrVehicleCountTotal = 0;
        mtrOccupancyRateSum = 0.0;

        // Reset passenger mode choice counters
        currentTaxiPassengers = 0;
        currentBusPassengers = 0;
        currentMtrPassengers = 0;
        currentPrivateCarPassengers = 0;
    }

    // Calculate average waiting passenger counts for stations
    private void calculateStationWaitingCounts() {
        // Calculate for MTR stations
        Map<StationCode, MTRStation> mtrStations = mtrNetwork.getMtrStations();
        int totalMetroWaiting = 0;

        for (MTRStation station : mtrStations.values()) {
            totalMetroWaiting += station.getCurrentWaitingPassengerCount();
        }

        // Calculate average (rounded to nearest integer)
        int avgMetroWaiting = mtrStations.isEmpty() ? 0 :
                Math.round((float) totalMetroWaiting / mtrStations.size());
        metroStationWaitingCounts.add(avgMetroWaiting);

        // Calculate for Bus stations
        Map<String, BusStation> busStations = busNetwork.getBusStationMap();
        int totalBusWaiting = 0;

        for (BusStation station : busStations.values()) {
            totalBusWaiting += station.getCurrentWaitingPassengerCount();
        }

        // Calculate average (rounded to nearest integer)
        int avgBusWaiting = busStations.isEmpty() ? 0 :
                Math.round((float) totalBusWaiting / busStations.size());
        busStationWaitingCounts.add(avgBusWaiting);
    }

    private void writeOccupancyDataToJson() {
        try {
            // Create or read the existing JSON file
            JsonObject root;
            File file = new File(System.getProperty("user.dir")
                    + File.separator
                    + config.getProperty("log.globalStatistics.directory")
                    + File.separator
                    + config.getProperty("log.globalStatistics.GUI.filename"));

            if (file.exists()) {
                try (FileReader reader = new FileReader(file)) {
                    root = JsonParser.parseReader(reader).getAsJsonObject();
                }
            } else {
                root = new JsonObject();
            }

            // Create structure if it doesn't exist
            if (!root.has("multimodal_occupancy")) {
                root.add("multimodal_occupancy", new JsonObject());
            }

            JsonObject occupancy = root.getAsJsonObject("multimodal_occupancy");
            if (!occupancy.has("taxi")) {
                occupancy.add("taxi", new JsonObject());
            }

            JsonObject taxi = occupancy.getAsJsonObject("taxi");

            // Add all occupancy rates to the JSON object
            for (int i = 0; i < occupancyRates.size(); i++) {
                taxi.addProperty(String.valueOf(i + 1), occupancyRates.get(i));
            }

            // Add bus crowdedness data under occupancy
            if (!occupancy.has("bus")) {
                occupancy.add("bus", new JsonObject());
            }
            JsonObject bus = occupancy.getAsJsonObject("bus");
            for (int i = 0; i < busCrowdednessLevels.size(); i++) {
                bus.addProperty(String.valueOf(i + 1), busCrowdednessLevels.get(i));
            }

            // Add MTR crowdedness data under occupancy
            if (!occupancy.has("metro")) {
                occupancy.add("metro", new JsonObject());
            }
            JsonObject metro = occupancy.getAsJsonObject("metro");
            for (int i = 0; i < mtrCrowdednessLevels.size(); i++) {
                metro.addProperty(String.valueOf(i + 1), mtrCrowdednessLevels.get(i));
            }

            // Add mode choice statistics
            if (!root.has("passenger_mode_choice")) {
                root.add("passenger_mode_choice", new JsonObject());
            }
            JsonObject modeChoice = root.getAsJsonObject("passenger_mode_choice");

            // Add each transport mode's passenger counts
            addModeChoiceData(modeChoice, "taxi", taxiPassengerCounts);
            addModeChoiceData(modeChoice, "bus", busPassengerCounts);
            addModeChoiceData(modeChoice, "metro", mtrPassengerCounts);
            addModeChoiceData(modeChoice, "private_car", privateCarPassengerCounts);

            if (!root.has("transit_station_crowdedness")) {
                root.add("transit_station_crowdedness", new JsonObject());
            }
            JsonObject stationCrowdedness = root.getAsJsonObject("transit_station_crowdedness");

            // Add metro station waiting counts
            if (!stationCrowdedness.has("metro")) {
                stationCrowdedness.add("metro", new JsonObject());
            }
            JsonObject metroWaiting = stationCrowdedness.getAsJsonObject("metro");
            for (int i = 0; i < metroStationWaitingCounts.size(); i++) {
                metroWaiting.addProperty(String.valueOf(i + 1), metroStationWaitingCounts.get(i));
            }

            // Add bus station waiting counts
            if (!stationCrowdedness.has("bus")) {
                stationCrowdedness.add("bus", new JsonObject());
            }
            JsonObject busWaiting = stationCrowdedness.getAsJsonObject("bus");
            for (int i = 0; i < busStationWaitingCounts.size(); i++) {
                busWaiting.addProperty(String.valueOf(i + 1), busStationWaitingCounts.get(i));
            }

            // Add emission data
            if (config.getProperty("log.emission", "on").equals("on")) {
                if (!root.has("emissions")) {
                    root.add("emissions", new JsonObject());
                }
                JsonObject emissions = root.getAsJsonObject("emissions");

                // Get emission data from calculator
                Map<String, Map<String, Map<String, Double>>> emissionData = emissionCalculator.getEmissionData();

                // Add pollutant data
                for (String pollutant : emissionData.keySet()) {
                    if (!emissions.has(pollutant)) {
                        emissions.add(pollutant, new JsonObject());
                    }
                    JsonObject pollutantJson = emissions.getAsJsonObject(pollutant);

                    // Add vehicle type data
                    Map<String, Map<String, Double>> vehicleTypeData = emissionData.get(pollutant);
                    for (String vehicleType : vehicleTypeData.keySet()) {
                        if (!pollutantJson.has(vehicleType)) {
                            pollutantJson.add(vehicleType, new JsonObject());
                        }
                        JsonObject vehicleTypeJson = pollutantJson.getAsJsonObject(vehicleType);

                        // Add time window data
                        Map<String, Double> timeWindowData = vehicleTypeData.get(vehicleType);
                        for (Map.Entry<String, Double> entry : timeWindowData.entrySet()) {
                            vehicleTypeJson.addProperty(entry.getKey(), entry.getValue());
                        }
                    }
                }
            }

            // Write the JSON to file
            try (FileWriter writer = new FileWriter(file)) {
                // With this:
                Gson gson = new GsonBuilder()
                        .setPrettyPrinting()
                        .registerTypeAdapter(Double.class, new JsonSerializer<Double>() {
                            @Override
                            public JsonElement serialize(Double src, Type typeOfSrc, JsonSerializationContext context) {
                                if (src == src.longValue()) {
                                    return new JsonPrimitive(src.longValue());
                                }
                                return new JsonPrimitive(src);
                            }
                        })
                        .serializeSpecialFloatingPointValues() // Optional: handles Infinity and NaN
                        .create();
                writer.write(gson.toJson(root));
            }

        } catch (IOException e) {
            System.err.println("Error writing occupancy data to file: " + e.getMessage());
        }
    }

    private void addModeChoiceData(JsonObject parentObject, String modeName, List<Integer> passengerCounts) {
        if (!parentObject.has(modeName)) {
            parentObject.add(modeName, new JsonObject());
        }
        JsonObject modeObject = parentObject.getAsJsonObject(modeName);

        for (int i = 0; i < passengerCounts.size(); i++) {
            modeObject.addProperty(String.valueOf(i + 1), passengerCounts.get(i));
        }
    }

    // TODO: modify function return type when needed
    public void simulate() throws IOException, InterruptedException {
        int tInitial = Integer.parseInt(config.getProperty("simulation.tInitial"));
        int tEnd = Integer.parseInt(config.getProperty("simulation.tEnd"));
        int deltaT = Integer.parseInt(config.getProperty("simulation.deltaT"));
        int speedUpdateInterval = Integer.parseInt(config.getProperty("simulation.speedUpdateInterval"));
        int elapsedTimeAfterLastUpdate = 0;
        int loggingInterval = Integer.parseInt(config.getProperty("log.logInterval"));
        int elapsedTimeAfterLastLogging = 0;

        Map<Integer, MatchingValue> matchRes;
        int res = 0;

        List<Integer> hourMatch = new ArrayList<>();
        int lastHourMatch = 0;
        List<Passenger> busIncomingPassengers = new ArrayList<>();
        List<Passenger> mtrIncomingPassengers = new ArrayList<>();
        long busGeneratePassengerTime = 0;
        long railGeneratePassengerTime = 0;
        long publicTransitTotalTime = 0;
        long cruisingTime = 0;
        long taxiRoutingTime = 0;
        long matchingTime = 0;
        long privateModuleTime = 0;
        long statusUpdateTime = 0;
        long loopStartTime = System.nanoTime();

        // Initialize statistics related fields for bus and MTR
        int currentDeltaNewBusPassengerCount = 0;
        int currentStepNewMTRPassengerCount = 0;

        // Initialize time window size and threshold
        this.timeWindowSize = (tEnd - tInitial) / 24.0;
        this.nextTimeWindowThreshold = tInitial + timeWindowSize;

        for (int currentTime = tInitial; currentTime < tEnd; currentTime += deltaT) {
            setCurrentSimulationProgress(100 * (currentTime - tInitial) / (tEnd - tInitial));

            // Availability and timeout boundaries are applied before matching.
            simulator.updateTaxiShiftStatuses();
            simulator.expireWaitingTaxiPassengers();

            // TODO: decision/state update/data interaction should be placed here in future versions

            long startTime, endTime;

            if (config.getProperty("simulation.multimodal.transit").equals("on")) {
                // bus and rail passenger loading
                startTime = System.nanoTime();

//            busIncomingPassengers = SimUtil.BusPassenger(i, i + deltaT);
                busIncomingPassengers = "on".equalsIgnoreCase(
                        config.getProperty("simulation.multimodal.busDemand", "on"))
                        ? SimUtil.BusPassengerBatch(currentTime, currentTime + deltaT)
                        : new ArrayList<>();
                // calculate bus passenger ride fare
                busIncomingPassengers.forEach(passenger -> {
                    pricingService.calculateBusPrice(passenger.getPassengerId(),
                            passenger.getBusOriginStation(), passenger.getBusDestinationStation());
                });
                currentDeltaNewBusPassengerCount = busIncomingPassengers.size();
                endTime = System.nanoTime();
                busGeneratePassengerTime += endTime - startTime;

                startTime = System.nanoTime();
                int mtrPassengersPerStep = Integer.parseInt(
                        config.getProperty("simulation.multimodal.mtrPassengersPerStep", "500"));
                mtrIncomingPassengers = "on".equalsIgnoreCase(
                        config.getProperty("simulation.multimodal.mtrDemand", "on"))
                        ? SimUtil.randomRailTransitPassengerGenerator(mtrPassengersPerStep, currentTime,
                        mtrNetwork.getTravelPlanMaker())
                        : new ArrayList<>();
                // calculate MTR passenger ride fare
                mtrIncomingPassengers.forEach(passenger -> {
                    pricingService.calculateMetroPrice(passenger.getPassengerId(),
                            passenger.getMtrOriginStation(), passenger.getMtrDestinationStation());
                });
                currentStepNewMTRPassengerCount = mtrIncomingPassengers.size();
//            mtrIncomingPassengers = SimUtil.randomRailTransitPassengerGenerator(100, i,
//                    mtrNetwork.getTravelPlanMaker());
                endTime = System.nanoTime();
                railGeneratePassengerTime += endTime - startTime;
                // finished bus and rail passenger loading

                startTime = System.nanoTime();
                Map<String, List<Passenger>> simulateStepResult =
                        simulateStep(busIncomingPassengers, mtrIncomingPassengers);

                if (simulateStepResult != null && !simulateStepResult.isEmpty()) {
                    // Process exited bus passengers
                    List<Passenger> exitedBusPassengers = simulateStepResult.get("Bus");
                    if (exitedBusPassengers != null && !exitedBusPassengers.isEmpty()) {
                        for (Passenger passenger : exitedBusPassengers) {
                            TravelRecord<?, ?> record = passenger.getBusTravelRecord();
                            if (record != null) {
                                totalBusWaitingTime += record.getPlatformQueuingTime();
                                totalBusOnBoardTime += record.getOnBoardTime();
                            }
                        }
                        finishedBusPassengerCount += exitedBusPassengers.size();
                    }

                    // Process exited MTR passengers
                    List<Passenger> exitedMTRPassengers = simulateStepResult.get("MTR");
                    if (exitedMTRPassengers != null && !exitedMTRPassengers.isEmpty()) {
                        for (Passenger passenger : exitedMTRPassengers) {
                            TravelRecord<?, ?> record = passenger.getMtrTravelRecord();
                            if (record != null) {
                                totalMTRWaitingTime += record.getPlatformQueuingTime();
                                totalMTROnBoardTime += record.getOnBoardTime();
                            }
                        }
                        finishedMTRPassengerCount += exitedMTRPassengers.size();
                    }
                }

                busIncomingPassengers.clear();
                mtrIncomingPassengers.clear();
                endTime = System.nanoTime();
                publicTransitTotalTime += endTime - startTime;
            }
            // Taxi and private module update
            // 司机巡游
            startTime = System.nanoTime();
            if (Objects.equals(config.getProperty("simulation.cruising"), "true")) {
                simulator.cruisingStep();
            }
            endTime = System.nanoTime();
            cruisingTime += endTime - startTime;

            // 记录taxi匹配模块耗时
            startTime = System.nanoTime();

            Map<Integer, List<TravelPlan>> travelPlan = simulator.achieveNoMatchedPassengersTravelPlan();
            // achieve passenger travel plan by travel price
            Map<Integer, TravelPlan> priceActions = service.getPricingActions(travelPlan);
            // unfinished passengers info
            Map<Integer, Passenger> passengerMap = simulator.achieveNoMatchedPassengers();
            // car info
            List<Car> carList = simulator.achieveNoMatchedCar();
            // achieve matching actions res
            matchRes = service.getMatchingActions(priceActions, passengerMap, carList,
                    Integer.parseInt(config.getProperty("simulation.matchingRadius")));
            endTime = System.nanoTime();
            matchingTime += endTime - startTime;

            // 记录私家车routing耗时
            startTime = System.nanoTime();
            Integer currentDeltaNewPrivateCarCount =  simulator.handlePrivateOrder(priceActions, passengerMap);
            endTime = System.nanoTime();
            privateModuleTime += endTime - startTime;

            // update driver status and passenger status
            startTime = System.nanoTime();
            int unfinished = simulator.passengerRouteUpdate(matchRes);
//            if (passengerMap.size() > 0) {
//                System.out.println("passenger num "+ passengerMap.size());
//                System.out.println("match num "+ matchRes.size());
//                System.out.println("unfinished num "+ unfinished);
//            }
            endTime = System.nanoTime();
            taxiRoutingTime += endTime - startTime;

            res = res + matchRes.size();
            lastHourMatch = recordEachHourMatchingRate(res, hourMatch, lastHourMatch, currentTime, deltaT);
            // status update
            startTime = System.nanoTime();
            Integer currentDeltaNewTaxiPassengerCount = simulator.statusUpdate(matchRes, busNetwork);
            endTime = System.nanoTime();
            statusUpdateTime += endTime - startTime;

            // time update
            simulator.setCurrentTime(simulator.getCurrentTime() + deltaT);
            elapsedTimeAfterLastUpdate += deltaT;
            elapsedTimeAfterLastLogging += deltaT;

            // call speed update regularly
            if (elapsedTimeAfterLastUpdate >= speedUpdateInterval) {
                // Calculate emissions after speed update
                if (config.getProperty("log.emission").equals("on")) {
                    emissionCalculator.calculateEmissions(
                            simulator.getVehicles(),
                            busNetwork,
                            simulator.getPrivateCars(),
                            currentTime,
                            currentTimeWindow
                    );
                }
                SimUtil.speedUpdate(simulator.getVehicles(), busNetwork, simulator.getPrivateCars(),
                        simulator.getCurrentTime(), simulator.networkV2);
                elapsedTimeAfterLastUpdate -= speedUpdateInterval;
            }

            // call vehicle status count regularly

            if (config.getProperty("log").equals("on") && config.getProperty("log.globalStatistics").equals("on")) {
                countCurrentDeltaVehicleStatusesParallel();
                calculateCurrentDeltaTransitOccupancy();
                countCurrentDeltaPassengerModeChoice(currentDeltaNewTaxiPassengerCount,
                        currentDeltaNewBusPassengerCount, currentStepNewMTRPassengerCount,
                        currentDeltaNewPrivateCarCount);
                if ((currentTime + deltaT) >= nextTimeWindowThreshold
                        || currentTime == tEnd - deltaT) {

                    calculateAndRecordOccupancy();
                    calculateAndStoreTransitCrowdedness();
                    storePassengerModeChoiceCounts();
                    calculateStationWaitingCounts();
                    resetStatisticsCounters();
                    // update next time window threshold
                    currentTimeWindow++;
                    nextTimeWindowThreshold += timeWindowSize;
                }
            }


            // call logging regularly
            if (elapsedTimeAfterLastLogging >= loggingInterval && config.getProperty("log").equals("on")) {
                if (config.getProperty("log.vehicleStatistics").equals("on")) {
                    simulator.logVehicleStatus(busNetwork, currentTime, currentIteration);
                }
                if (config.getProperty("log.trafficflow").equals("on")) {
                    simulator.logTrafficFlow(busNetwork, currentTime, currentIteration);
                }
                elapsedTimeAfterLastLogging -= loggingInterval;
            }
            int lastProgress = currentTime * 100 / 86400;
            int currentProgress = (currentTime + deltaT) * 100 / 86400;
            if (lastProgress != currentProgress) {
                SimUtil.printStepTimeCost(hourMatch, busGeneratePassengerTime, railGeneratePassengerTime,
                        publicTransitTotalTime, cruisingTime, taxiRoutingTime, matchingTime, privateModuleTime,
                        statusUpdateTime, this.getCurrentSimulationProgress());
            }
        }

        // logging transit network related statistics
        if (config.getProperty("simulation.multimodal.transit").equals("on")) {
            mtrNetwork.logNetworkPersonTimeMap();
            busNetwork.logNetworkPersonTimeMap();
        }
        if (config.getProperty("log.multimodal.passengerWaitCount").equals("on") &&
            config.getProperty("log").equals("on")) {
            mtrNetwork.logStationAccessRecord();
            busNetwork.logStationAccessRecord();
        }
        // logging global statistics
        if (config.getProperty("log").equals("on") && config.getProperty("log.globalStatistics").equals("on")) {
            writeOccupancyDataToJson();
        }
        SimUtil.writeHourlyLinkFlowCsv(currentIteration);
        SimUtil.writeTaxiKpiCsv(currentIteration, tInitial, tEnd);
        SimUtil.writeBusDemandAuditCsv(currentIteration);

        long loopEndTime = System.nanoTime();

        SimUtil.printTotalTimeCost(hourMatch, busGeneratePassengerTime, railGeneratePassengerTime, publicTransitTotalTime,
                cruisingTime, taxiRoutingTime, matchingTime, statusUpdateTime, loopStartTime, loopEndTime);
        Utils.TaxiKpiRecorder.TaxiKpiSummary taxiKpi = SimUtil.getTaxiKpiSummary();
        System.out.printf(Locale.ROOT,
                "Taxi KPI: arrivals=%d, matched=%d, timedOut=%d, pending=%d, "
                        + "matchingShare=%.6f, resolvedMatchRate=%.6f, "
                        + "pickedUp=%d, meanDispatchWaitSeconds=%.2f, "
                        + "meanPassengerWaitToPickupSeconds=%.2f, "
                        + "occupiedOnline=%.6f, engagedOnline=%.6f%n",
                taxiKpi.getArrivals(), taxiKpi.getMatched(), taxiKpi.getTimedOut(),
                taxiKpi.getPending(), taxiKpi.getMatchingShareOfArrivals(),
                taxiKpi.getResolvedMatchRate(), taxiKpi.getPickedUp(),
                taxiKpi.getMatchedRequestToMatchWaitMeanSeconds(),
                taxiKpi.getPickedUpRequestToPickupWaitMeanSeconds(),
                taxiKpi.getOccupiedOnline(), taxiKpi.getEngagedOnline());
        System.out.printf(Locale.ROOT,
                "Bus demand audit: raw=%d, routed=%d, missingPlans=%d, failedTasks=%d%n",
                SimUtil.getBusDemandRawRecords(), SimUtil.getBusDemandRoutedRecords(),
                SimUtil.getBusDemandMissingPlans(), SimUtil.getBusDemandFailedTasks());

        if (config.getProperty("log").equals("on")) {
            SimUtil.printGlobalStatistics(finishedBusPassengerCount, finishedMTRPassengerCount, totalBusWaitingTime,
            totalBusOnBoardTime, totalMTRWaitingTime, totalMTROnBoardTime, simulator, pricingService);
        }
    }

//    private void printStepTimeCost(int deltaT, List<Integer> hourMatch, long busGeneratePassengerTime,
//                                   long railGeneratePassengerTime, long publicTransitTotalTime, long cruisingTime,
//                                   long taxiRoutingTime, long matchingTime, long privateModuleTime,
//                                   long statusUpdateTime, int i) {
//        System.out.print("\rProgress: " + getCurrentSimulationProgress() + "%");
//        System.out.println(hourMatch);
//        System.out.println("Timing Results (in milliseconds):");
//        System.out.println("Bus Generate Passenger Time: " + busGeneratePassengerTime / 1e9 + " s");
//        System.out.println("Rail Generate Passenger Time: " + railGeneratePassengerTime / 1e9 + " s");
//        System.out.println("Public Transit Total Time: " + publicTransitTotalTime / 1e9 + " s");
//        System.out.println("Bus Read Json File Time: " + SimUtil.jsonReadTime / 1e9 + " s");
//        System.out.println("Bus Read Json File Time: " + SimUtil.jsonReadTime / 1e9 + " s");
//        System.out.println("Bus Lookup Database Time: " + SimUtil.databaseReadTime / 1e9 + " s");
//        System.out.println("Cruising Time: " + cruisingTime / 1e9 + " s");
//        System.out.println("Matching Time: " + matchingTime / 1e9 + " s");
//        System.out.println("Taxi Routing Time: " + taxiRoutingTime / 1e9 + " s");
//        System.out.println("Private Module Time: " + privateModuleTime / 1e9 + " s");
//        System.out.println("Status Update Time: " + statusUpdateTime / 1e9 + " s");
//        System.out.println(now());
//    }
//
//    private void printTotalTimeCost(List<Integer> hourMatch, long busGeneratePassengerTime,
//                                    long railGeneratePassengerTime, long publicTransitTotalTime, long cruisingTime,
//                                    long taxiRoutingTime, long matchingTime, long statusUpdateTime, long loopStartTime,
//                                    long loopEndTime) {
//        // print taxi match rate hourly
//        System.out.println(hourMatch);
//        System.out.println("Timing Results (in milliseconds):");
//        System.out.println("Bus Generate Passenger Time: " + busGeneratePassengerTime / 1e9 + " s");
//        System.out.println("Rail Generate Passenger Time: " + railGeneratePassengerTime / 1e9 + " s");
//        System.out.println("Public Transit Total Time: " + publicTransitTotalTime / 1e9 + " s");
//        System.out.println("Bus Read Json File Time: " + SimUtil.jsonReadTime / 1e9 + " s");
//        System.out.println("Bus Read Json File Time: " + SimUtil.jsonReadTime / 1e9 + " s");
//        System.out.println("Bus Lookup Database Time: " + SimUtil.databaseReadTime / 1e9 + " s");
//        System.out.println("Cruising Time: " + cruisingTime / 1e9 + " s");
//        System.out.println("Routing Time: " + taxiRoutingTime / 1e9 + " s");
//        System.out.println("Matching Time: " + matchingTime / 1e9 + " s");
//        System.out.println("Status Update Time: " + statusUpdateTime / 1e9 + " s");
//        System.out.println("Simulation Total Time: " + (loopEndTime - loopStartTime) / 1e9 + " s");
//        System.out.println("private not running count : " + PrivateCarService.PRIVATE_COUNT);
//        System.out.println("private running count : " + Simulator.privateCount);
//    }

    /**
     * function：record each hour matching rate
     *
     * @param res           matching order number
     * @param hourMatch     each hour matching rate
     * @param lastHourMatch last time matching order number
     * @param i             current simulate epoch
     * @return int
     */
    private int recordEachHourMatchingRate(int res, List<Integer> hourMatch,
                                           int lastHourMatch, int i, int deltaT) {
        if ((i + deltaT) % 3600 == 0) {
            hourMatch.add(res - lastHourMatch);
            lastHourMatch = res;
        }
        return lastHourMatch;
    }

    // TODO: modify function return type and parameters when needed
    public Map<String, List<Passenger>> simulateStep(List<Passenger> busIncomingPassengers,
                                                     List<Passenger> mtrIncomingPassengers) {
        // TODO: 调用simulator的steps
        List<Passenger> busExitingPassengers = busNetwork.busSimulateStep(busIncomingPassengers);
        List<Passenger> mtrExitingPassengers = mtrNetwork.mtrSimulateStep(mtrIncomingPassengers);

        // return passengers leaving simulation from different systems to a map for quick lookup
        Map<String, List<Passenger>> simulateStepResult = new HashMap<>();
        simulateStepResult.put("Bus", busExitingPassengers);
        simulateStepResult.put("MTR", mtrExitingPassengers);
        return simulateStepResult;
    }

    public void validateConfig(Properties config) {
        // TODO: copy the validation to Simulation Controller to return 400 badrequest if needed
        // Retrieve the values as strings
        String startTimeStr = config.getProperty("simulation.tInitial");
        String endTimeStr = config.getProperty("simulation.tEnd");

        // Parse the values into integers (or any other appropriate type)
        int startTime = Integer.parseInt(startTimeStr);
        int endTime = Integer.parseInt(endTimeStr);

        // Your custom logic to check the validity of the settings
        if (startTime >= endTime) {
            throw new IllegalArgumentException("Config error: simulation.tInitial must be less than simulation.tEnd.");
        }

        // TODO: Add further Checks
    }

    public void initialize() throws IOException, IllegalArgumentException {
        System.setProperty("user.dir", this.projectRootPath);
        SmartSimLauncher.passengerCount = new AtomicInteger(0);
        config = loadConfig();
        SimUtil.resetLinkFlowRecorder();
        SimUtil.resetTaxiKpiRecorder();
        SimUtil.resetBusDemandAudit();
        currentSimulationProgress = 0;
        validateConfig(config);
        pricingService = new PricingService(config);
        simulator = new Simulator(config, pricingService);
        simulator.reset();
        service = new Service();
        mtrNetwork = new MTRNetwork(config, pricingService);
        busNetwork = new BusNetwork(config, simulator.networkV2, pricingService);

        // Initialize emission calculator
        emissionDataFile = System.getProperty("user.dir")
                + File.separator + config.getProperty("file.emissionTable");
        System.out.println(emissionDataFile); // TODO: Delete this debug print
        emissionCalculator = new EmissionCalculator(emissionDataFile);
    }

    public void cleanUpThreadPools() {
        simulator.shutdownSimulatorThreadPools();
    }

    public void cleanUp() {
        SimUtil.shutdownMongoRelatives();
//        LogManager.shutdown();
        if (simulator != null) {
            simulator.shutdownSimulatorThreadPools();
        }
    }

    public static void main(String[] args) throws IOException, InterruptedException {

        // when testing
        SmartSimLauncher simLauncher = new SmartSimLauncher(System.getProperty("user.dir")
                + File.separator + "CoreModule" + File.separator + "src" + File.separator + "main"
                + File.separator + "resources");

        for (int i = 0; i < 1; i++) {
            long startTime, endTime;
            startTime = System.nanoTime();
            try {
                simLauncher.initialize();
                // updating current iteration
                SimUtil.currentIteration = i;
                currentIteration = i;
                simLauncher.simulate();
            } finally {
                // Ensure a routing/data exception cannot leave non-daemon pools
                // alive and make the Maven process appear hung.
                simLauncher.cleanUp();
            }
            endTime = System.nanoTime();
            System.out.printf("Iteration %d running time: %.2f seconds%n",
                    currentIteration, (endTime - startTime) / 1e9);
        }

        System.gc();

        if (simLauncher.config.getProperty("development.debug_mode").equals("on")){
            Map<Thread, StackTraceElement[]> allThreads = Thread.getAllStackTraces();
            for (Thread thread : allThreads.keySet()) {
                System.out.println("Thread: " + thread.getName() + " - State: " + thread.getState());
            }
            Thread.getAllStackTraces().forEach((t, st) -> {
                if (t.getName().startsWith("pool-3-thread")) {
                    System.out.println("=== " + t.getName() + " ===");
                    Arrays.stream(st).forEach(System.out::println);
                }
            });
        }
    }
}
