package EntityModule.Transportation;

import EntityModule.Facilities.LineCode;
import EntityModule.Facilities.StationCode;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Getter;
import lombok.Setter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;

@Setter
@Getter
public class MTRTrainFactory {

    private static final Logger logger = LogManager.getLogger(MTRTrainFactory.class);

    /**
     * time step for simulation
     */
    private int deltaT;

    /**
     * Time to next train dispatch action on both ends
     */
    private Map<LineCode, Integer> timeToNextTrain;

    /**
     * Schedule of train dispatch
     */
    private Map<LineCode, Integer> initialTimes;

    /**
     * For KTL and EAL, we temporarily use a simple schedule
     * On KTL, 3+1 pattern for Po Lam and LOHAS Park
     * On EAL, 2+1 pattern for Lo Wu and Lok Ma Chau
     */
    private Map<LineCode, Integer> specialArrangement;

    /**
     * counter for if next train should be special arrangement, 0 indicates a special arrangement
     * after dispatching special train, counter is reset
     */
    private Map<LineCode, Integer> countToNextSpecialArrangement;

    /**
     * Line - origin station - (destination station, linked list of stations that will be traveled
     */
    private Map<LineCode, Map<StationCode, Map<StationCode, LinkedList<StationCode>>>> trainRoutePlan;

    /**
     * stations that have special arrangements
     */
    private Set<StationCode> specialStations;

    private static int idCounter = 0;


    /**
     * Constructor of MTRTrainFactory. Initializing the designed dispatching frequency of trains and real-time countdown
     * for next train.
     * @param trainRoutePlanFilePath precomputed train route file path
     * @param deltaT simulation time step, will be used for next train's time
     */
    public MTRTrainFactory(String trainRoutePlanFilePath, int deltaT) {
        this.deltaT = deltaT;

        // Dispatch schedule
        this.initialTimes = new HashMap<>();
        this.initialTimes.put(LineCode.AEL, 10 * 60); // 机场快线
        this.initialTimes.put(LineCode.DRL, 5 * 60); // 迪士尼线
        this.initialTimes.put(LineCode.EAL, 5 * 60); // 东铁线
        this.initialTimes.put(LineCode.ISL, 5 * 60); // 港岛线
        this.initialTimes.put(LineCode.KTL, 5 * 60); // 观塘线
        this.initialTimes.put(LineCode.SIL, 5 * 60); // 南港岛线
        this.initialTimes.put(LineCode.TCL, 7 * 60); // 东涌线
        this.initialTimes.put(LineCode.TKL, 5 * 60); // 将军澳线
        this.initialTimes.put(LineCode.TML, 7 * 60); // 屯马线
        this.initialTimes.put(LineCode.TWL, 5 * 60); // 荃湾线

        this.timeToNextTrain = new HashMap<>();
//        this.timeToNextTrain.putAll(initialTimes);
        this.timeToNextTrain.put(LineCode.AEL, 0); // 机场快线
        this.timeToNextTrain.put(LineCode.DRL, 0); // 迪士尼线
        this.timeToNextTrain.put(LineCode.EAL, 0); // 东铁线
        this.timeToNextTrain.put(LineCode.ISL, 0); // 港岛线
        this.timeToNextTrain.put(LineCode.KTL, 0); // 观塘线
        this.timeToNextTrain.put(LineCode.SIL, 0); // 南港岛线
        this.timeToNextTrain.put(LineCode.TCL, 0); // 东涌线
        this.timeToNextTrain.put(LineCode.TKL, 0); // 将军澳线
        this.timeToNextTrain.put(LineCode.TML, 0); // 屯马线
        this.timeToNextTrain.put(LineCode.TWL, 0); // 荃湾线

        // Special Arrangements
        this.specialArrangement = new HashMap<>();
        this.specialArrangement.put(LineCode.TKL, 3);
        this.specialArrangement.put(LineCode.EAL, 2);
        this.countToNextSpecialArrangement = new HashMap<>();
        this.countToNextSpecialArrangement.putAll(specialArrangement);
        this.specialStations = new HashSet<>();
        this.specialStations.add(StationCode.LMC);
        this.specialStations.add(StationCode.LHP);
        loadTrainRoutePlan(trainRoutePlanFilePath);
    }

    /**
     * Initializes the routePlan that will be loaded in train creation
     * Use LineCode to query all origins on a line, for each origin, there may exist multiple terminals
     * The LinkedList is untraveled stations on that direction
     *
     * @param trainRoutePlanFilePath
     */
    private void loadTrainRoutePlan(String trainRoutePlanFilePath) {
        // Read the JSON file
        String jsonContent;
        try {
            jsonContent = new String(Files.readAllBytes(Paths.get(trainRoutePlanFilePath)));
        } catch (IOException e) {
            throw new RuntimeException("Failed to read train route plan file", e);
        }

        // Create an ObjectMapper instance
        ObjectMapper mapper = new ObjectMapper();

        // Define the TypeReference for the nested Map
        TypeReference<Map<String, Map<String, Map<String, List<String>>>>> typeRef =
                new TypeReference<Map<String, Map<String, Map<String, List<String>>>>>() {
                };

        // Parse the JSON string into the nested Map structure
        Map<String, Map<String, Map<String, List<String>>>> parsedMap;
        try {
            parsedMap = mapper.readValue(jsonContent, typeRef);
        } catch (IOException e) {
            throw new RuntimeException("Failed to parse train route plan JSON", e);
        }

        // Initialize your trainRoutePlan with the appropriate types
        this.trainRoutePlan = new EnumMap<>(LineCode.class);

        // Convert the parsed map into the desired structure
        for (Map.Entry<String, Map<String, Map<String, List<String>>>> lineEntry : parsedMap.entrySet()) {
            LineCode lineCode = LineCode.valueOf(lineEntry.getKey()); // convert string to LineCode enum
            Map<StationCode, Map<StationCode, LinkedList<StationCode>>> stationMap = new EnumMap<>(StationCode.class);

            for (Map.Entry<String, Map<String, List<String>>> originEntry : lineEntry.getValue().entrySet()) {
                StationCode originCode = StationCode.valueOf(originEntry.getKey()); // convert string to StationCode enum
                Map<StationCode, LinkedList<StationCode>> destinationMap = new EnumMap<>(StationCode.class);

                for (Map.Entry<String, List<String>> destEntry : originEntry.getValue().entrySet()) {
                    StationCode destinationCode = StationCode.valueOf(destEntry.getKey()); // convert string to StationCode enum
                    LinkedList<StationCode> route = new LinkedList<>();
                    for (String station : destEntry.getValue()) {
                        route.add(StationCode.valueOf(station)); // convert string to StationCode enum
                    }
                    destinationMap.put(destinationCode, route);
                }

                stationMap.put(originCode, destinationMap);
            }

            this.trainRoutePlan.put(lineCode, stationMap);
        }
    }

    /**
     * Helper method for generating a new train.
     * @param line the railway line it belongs to
     * @param origin origin station of this new train
     * @param terminal destination station of this new train
     * @param routePlan the precomputed route of this new train
     * @return a new MTRTrain instance with the parameters above
     */
    public MTRTrain createMTRTrain(int id, LineCode line, StationCode origin, StationCode terminal,
                                   LinkedList<StationCode> routePlan) {
        MTRTrain train = new MTRTrain(origin, terminal);
        train.setId(id);
        train.setLine(line);
        train.setRoutePlan(routePlan); // Empty route plan
        train.setPassengerOnBoard(new HashMap<>()); // Empty passenger map
        train.setCurrentStation(train.getOriginStation()); // train starts from origin station
        train.setNextStation(train.getRoutePlan().poll()); // get the next station for train, remove it from the queue
        // TODO: Set other properties or defaults if needed
        return train;
    }

    /**
     * helper method for unit test to get route plan of certain line's certain direction
     * @param desiredLine line to query
     * @param originStationCode origin station on that direction
     * @param destStationCode destination station on that direction
     * @return the corresponding route plan (LinkedList) of parameters above
     */
    public LinkedList<StationCode> getRoutePlan(LineCode desiredLine, StationCode originStationCode, StationCode destStationCode) {
        if (!trainRoutePlan.containsKey(desiredLine)) {
            logger.error("Invalid route: Line={}", desiredLine);
            return null;
        }

        // Check if the origin station exists within this line
        Map<StationCode, Map<StationCode, LinkedList<StationCode>>> originMap = trainRoutePlan.get(desiredLine);
        if (originMap == null || !originMap.containsKey(originStationCode)) {
            logger.error("Invalid route: Line={}, Origin={}", desiredLine, originStationCode);
            return null;
        }

        // Check if the destination station exists for the given origin station within this line
        Map<StationCode, LinkedList<StationCode>> destinationMap = originMap.get(originStationCode);
        if (destinationMap == null || !destinationMap.containsKey(destStationCode)) {
            logger.error("Invalid route: Line={}, Origin={}, Destination={}",
                    desiredLine, originStationCode, destStationCode);
            return null;
        }

        LinkedList<StationCode> routePlan = destinationMap.get(destStationCode);
        if (routePlan == null) {
            logger.error("Route database is empty for: Line={}, Origin={}, Destination={}",
                    desiredLine, originStationCode, destStationCode);
            return null;
        } else {
            return routePlan;
        }
    }

    /**
     * Called regularly, checks every line for whether dispatch a new train or keep waiting. It also handles special
     * lines such as Y shaped East Rail Line, dispatching trains in a semi round-robin pattern
     * @param runningTrains a 2-D map monitoring trains on each line's each direction in a FIFO queue
     * @return the updated runningTrains 2-D map
     */
    public Map<LineCode, Map<StationCode, ArrayDeque<MTRTrain>>> dispatchTrain
            (Map<LineCode, Map<StationCode, ArrayDeque<MTRTrain>>> runningTrains) {
        boolean specialLine = false;
        boolean specialTrain = false;

        // Check every line
        for (Map.Entry<LineCode, Integer> line : this.timeToNextTrain.entrySet()) {
            LineCode currentLineCode = line.getKey();
            Integer remainingTime = line.getValue();
            if (remainingTime <= 0) { // Dispatch new train on currentLine
                if (currentLineCode == LineCode.EAL || currentLineCode == LineCode.TKL) {
                    specialLine = true;
                    // e.g.: Lok Ma Chau
                    int currentCount = this.countToNextSpecialArrangement.get(currentLineCode);
                    if (currentCount == 0) {
                        // time to dispatch special trains
                        specialTrain = true;
                        // restore counter
                        this.countToNextSpecialArrangement.put(currentLineCode, this.specialArrangement.get(currentLineCode));
                    } else {
                        // Decrement the count by 1
                        currentCount--;
                        this.countToNextSpecialArrangement.put(currentLineCode, currentCount);
                    }
                }
                // get the line that we will insert trains into
                Map<StationCode, ArrayDeque<MTRTrain>> targetLine = runningTrains.get(currentLineCode);

                // get the routeplan on the line that needs to dispatch new trains
                Map<StationCode, Map<StationCode, LinkedList<StationCode>>> currentLineRoutePlan =
                        this.trainRoutePlan.get(currentLineCode);

                // go through all origin stations and check if they are qualified to dispatch a new train
                for (Map.Entry<StationCode, Map<StationCode, LinkedList<StationCode>>> currentDirectionRouteMap :
                        currentLineRoutePlan.entrySet()) {
                    StationCode originStation = currentDirectionRouteMap.getKey();
                    Map<StationCode, LinkedList<StationCode>> directions = currentDirectionRouteMap.getValue();
                    for (Map.Entry<StationCode, LinkedList<StationCode>> direction : directions.entrySet()) {
                        StationCode terminalStation = direction.getKey();
                        // Special arrangement for East Rail Line and Tsueng Kwan O line
                        // everytime a line is ready to dispatch train, we let both ends dispatch one train
                        // for special lines like A to B/C, either dispatch A<->B or A<->C
                        // if this is not time to dispatch special train, then neither origin nor terminal should be specialstations
                        // if this is time to dispatch special train, then only dispatch if either origin or terminal is in specialstations
                        if (specialLine) {
                            if (specialTrain) {
                                if (this.specialStations.contains(originStation) || this.specialStations.contains(terminalStation)) {
                                    LinkedList<StationCode> routePlan = new LinkedList<>();
                                    routePlan.addAll(direction.getValue());
                                    // Collect all information to create a new Train, and add it to running Train Queue
                                    MTRTrain newTrain = createMTRTrain(idCounter++, currentLineCode, originStation, terminalStation, routePlan);
                                    targetLine.get(terminalStation).add(newTrain);
                                }
                            } else {
                                if (!this.specialStations.contains(originStation) && !this.specialStations.contains(terminalStation)) {
                                    LinkedList<StationCode> routePlan = new LinkedList<>();
                                    routePlan.addAll(direction.getValue());
                                    // Collect all information to create a new Train, and add it to running Train Queue
                                    MTRTrain newTrain = createMTRTrain(idCounter++, currentLineCode, originStation, terminalStation, routePlan);
                                    targetLine.get(terminalStation).add(newTrain);
                                }
                            }
                        } else {
                            LinkedList<StationCode> routePlan = new LinkedList<>();
                            routePlan.addAll(direction.getValue());
                            // Collect all information to create a new Train, and add it to running Train Queue
                            MTRTrain newTrain = createMTRTrain(idCounter++, currentLineCode, originStation, terminalStation, routePlan);
                            targetLine.get(terminalStation).add(newTrain);
                        }
                    }
                }
            }
            // Decrement countdown for next train
            specialLine = false;
            specialTrain = false;
        }
        for (Map.Entry<LineCode, Integer> entry : this.timeToNextTrain.entrySet()) {
            int currentTime = entry.getValue();
            if (currentTime <= 0) {
                entry.setValue(this.initialTimes.get(entry.getKey()));
            } else {
                currentTime -= this.deltaT;
                entry.setValue(currentTime);
            }
        }
        return runningTrains;
    }

}