package EntityModule.Facilities;

import DataModule.Statistics.MTRStatistics;
import EntityModule.Demand.Passenger;
import EntityModule.Demand.TravelRecord;
import EntityModule.Transportation.MTRTrain;
import EntityModule.Transportation.MTRTrainFactory;
import EntityModule.Transportation.PublicVehicleStatus;
import OSMModule.NetworkV2;
import PricingModule.PricingService;
import RoutingModule.MTRTravelPlanMaker;
import Utils.SimUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.opencsv.CSVReader;
import lombok.Getter;
import lombok.Setter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Coord;
import org.matsim.core.network.NetworkUtils;

import java.io.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Setter
@Getter
public class MTRNetwork {

    /**
     * statistics logger
     */
    private static final Logger LOGGER = LogManager.getLogger(MTRNetwork.class);

    /**
     * road network
     */
    public NetworkV2 networkV2;

    /**
     * current time tracker
     */
    private int currentTime;

    /**
     * same as global deltaT, time step of simulation
     * NOTICE: deltaT should not be given a value that is too big, preferably less than 60 seconds
     */
    private int deltaT;

    /**
     * map of StationCode to corresponding MTRStation instances, a global mtrStation tracker
     */
    private Map<StationCode, MTRStation> mtrStations;

    /**
     * map of LineCode to stationCodes on this line. Currently, there is no usage of this map
     */
    @Deprecated
    private Map<LineCode, List<StationCode>> networkMap; // TODO: figure out if this is needed

    /**
     * tracker of all trains running in the system. outer key is LineCode of the line that the train serves, inner key
     * is the destination (or direction) that the train bounds for
     */
    private Map<LineCode, Map<StationCode, ArrayDeque<MTRTrain>>> runningTrains;

    /**
     * train factory instance for creating new trains
     */
    private MTRTrainFactory trainFactory;

    /**
     * provides travel plan factory and looking up service, for quick access of best route between two stations
     */
    private MTRTravelPlanMaker travelPlanMaker;

    /**
     * a map of all passengers travelling in the network.
     */
    private ConcurrentHashMap<Integer, Passenger> passengerInNetwork;

    /**
     * designed to monitor passengers that are walking between/within stations for interchange.
     */
    @Deprecated
    private ConcurrentHashMap<Integer, Passenger> interchangingPassengers; // FIXME: this map is never used

    /**
     * loaded from config.properties
     */
    private static Properties config;

    /**
     * statistics for rail network
     */
    private MTRStatistics mtrStatistics;

    /**
     * pricing service for MTR network
     */
    private PricingService pricingService;

    public MTRNetwork(Properties props, PricingService pricingService) {
        config = props;
        this.currentTime = 0;
        this.deltaT = Integer.parseInt(config.getProperty("simulation.deltaT"));
        this.mtrStations = new HashMap<>();
        this.networkMap = new HashMap<>();
        this.runningTrains = new HashMap<>();
        this.trainFactory = new MTRTrainFactory(System.getProperty("user.dir")
                + File.separator + config.getProperty("file.mtr.networkRouteplan"), deltaT);
        this.travelPlanMaker = new MTRTravelPlanMaker(System.getProperty("user.dir")
                + File.separator + config.getProperty("file.mtr.passengerTravelplan"));
        this.passengerInNetwork = new ConcurrentHashMap<>();
        this.interchangingPassengers = new ConcurrentHashMap<>();
        this.mtrStatistics = new MTRStatistics(new HashMap<>());
        this.pricingService = pricingService;
        loadRoadNetwork();
        loadNetworkData(System.getProperty("user.dir")
                + File.separator + config.getProperty("file.mtr.networkTopology")); // Basic information of each station
        loadSingleStationRouteMap(System.getProperty("user.dir")
                + File.separator + config.getProperty("file.mtr.untraveledStations")); // routeMap at each Station
        initializeRunningTrains(System.getProperty("user.dir")
                + File.separator + config.getProperty("file.mtr.networkRouteplan")); // runningTrains for recording all running trains
        initializeAdjacentStationETA(System.getProperty("user.dir")
                + File.separator + config.getProperty("file.mtr.adjacentStationETA")); // travel time to adjacent stations
        // TODO: initialize the distance/time to next station
    }

    /**
     * helper method to create the road network
     */
    public void loadRoadNetwork() {
        this.networkV2 = new NetworkV2();
        this.networkV2.read(System.getProperty("user.dir")
                + File.separator + config.getProperty("file.roadnetwork"));
    }

    /**
     * Initializes the ETA from one station to all its adjacent stations, which will be used when a train arrives. The
     * train will read the information from the station that it is stopping at to determine the ETA to its next station.
     *
     * @param adjacentETAFilePath path to the adjacent station ETA source file
     */
    private void initializeAdjacentStationETA(String adjacentETAFilePath) {
        ObjectMapper objectMapper = new ObjectMapper();

        try {
            // Parse the JSON into a JsonNode object
            JsonNode rootNode = objectMapper.readTree(new File(adjacentETAFilePath));

            // Iterate over each line
            Iterator<String> lineCodes = rootNode.fieldNames();
            while (lineCodes.hasNext()) {
                String lineCodeStr = lineCodes.next();
                JsonNode travelInfosNode = rootNode.get(lineCodeStr);

                // Iterate over each travel info entry
                for (JsonNode travelInfoNode : travelInfosNode) {
                    StationCode fromStationCode = StationCode.valueOf(travelInfoNode.get("from").asText());
                    StationCode toStationCode = StationCode.valueOf(travelInfoNode.get("to").asText());
                    int duration = travelInfoNode.get("duration").asInt();

                    // Update the mtrStations map
                    MTRStation fromStation = mtrStations.get(fromStationCode);
                    MTRStation toStation = mtrStations.get(toStationCode);

                    fromStation.getAdjacentStationETA().put(toStationCode, duration);
                    toStation.getAdjacentStationETA().put(fromStationCode, duration);
                }
            }
        } catch (IOException e) {
            LOGGER.error("IOException encountered at loading station adjacency information files. " +
                    "File path is {}", adjacentETAFilePath);
        }
    }

    /**
     * Initializes the global train tracker of network, a map of LineCode as key and FIFO queue as value. This data
     * structure will be passed to MTRTrainFactory for scheduled train dispatching.
     *
     * @param networkRoutePlanFilePath file path of route plan source file
     */
    private void initializeRunningTrains(String networkRoutePlanFilePath) {
        ObjectMapper objectMapper = new ObjectMapper();

        try {
            // Define the type reference for deserialization to only capture the first two levels
            TypeReference<Map<LineCode, Map<StationCode, Object>>> typeRef =
                    new TypeReference<Map<LineCode, Map<StationCode, Object>>>() {
                    };
            Map<LineCode, Map<StationCode, Object>> trainRoutePlan =
                    objectMapper.readValue(new File(networkRoutePlanFilePath), typeRef);

            // Initialize runningTrains map using the keys of the trainRoutePlan map
            runningTrains = new HashMap<>();
            for (Map.Entry<LineCode, Map<StationCode, Object>> lineEntry : trainRoutePlan.entrySet()) {
                LineCode lineCode = lineEntry.getKey();
                Map<StationCode, Object> stationsMap = lineEntry.getValue();
                Map<StationCode, ArrayDeque<MTRTrain>> stationTrainsMap = new HashMap<>();
                for (StationCode stationCode : stationsMap.keySet()) {
                    // For each terminal direction, initialize a new empty ArrayDeque<MTRTrain>
                    stationTrainsMap.put(stationCode, new ArrayDeque<>());
                }
                runningTrains.put(lineCode, stationTrainsMap);
            }
        } catch (IOException e) {
            LOGGER.error("IOException encountered at loading route plan files for train tracker. " +
                    "File path is {}", networkRoutePlanFilePath);
        }
    }

    /**
     * Initializes the routePlan at every station. For example: at Kowloon Station, there are 4 directions of 2 lines
     * To Airport on AEL, To Tung Chung on TCL, and To Hong Kong on both AEL and TCL
     * The information may be used in future
     *
     * @param untraveledStationFilePath file path of the remaining stations on each station's all directions
     */
    private void loadSingleStationRouteMap(String untraveledStationFilePath) {
        // initiazlize each station's routeMap Map
        File jsonFile = new File(untraveledStationFilePath);
        ObjectMapper objectMapper = new ObjectMapper();

        try {
            Map<String, Map<String, Map<String, List<String>>>> data = objectMapper.readValue(
                    jsonFile,
                    new TypeReference<Map<String, Map<String, Map<String, List<String>>>>>() {
                    }
            );
            // initialize
            for (Map.Entry<String, Map<String, Map<String, List<String>>>> lineEntry : data.entrySet()) {
                // lineEntry: each line
                for (Map.Entry<String, Map<String, List<String>>> stationEntry : lineEntry.getValue().entrySet()) {
                    // stationEntry: each station
                    StationCode currentStationCode = StationCode.valueOf(stationEntry.getKey());
                    MTRStation currentStation = this.mtrStations.get(currentStationCode);
                    Map<StationCode, List<StationCode>> routeMap = currentStation.getRouteMap();
                    // for all directions, load the untraveled stations
                    stationEntry.getValue().forEach((direction, path) -> {
                        if (!path.isEmpty()) {
                            StationCode terminalStationCode = StationCode.valueOf(direction);
                            List<StationCode> pathRemaining = path.stream()
                                    .map(StationCode::valueOf)
                                    .collect(Collectors.toList());
                            routeMap.put(terminalStationCode, pathRemaining);
                        }
                    });
                }
            }
            // initialize platform Queues, key should be the connected StationCode
            for (MTRStation station : mtrStations.values()) {
                for (StationCode key : station.getRouteMap().keySet()) {
                    station.getPlatformQueues().put(key, new ArrayDeque<>());
                }
            }
        } catch (IOException e) {
            LOGGER.error("IOException encountered at loading single station route map files. File path is {}",
                    untraveledStationFilePath);
        }
    }

    /**
     * Loads the basic information of MTR network, creating station instances and initialize basic information
     * such as stationid, coordinates, lines that supports, etc
     *
     * @param inputFilePath file path of basic information of MTR network
     */
    private void loadNetworkData(String inputFilePath) {
        File networkFile = new File(inputFilePath);
        try (BufferedReader br = new BufferedReader(new FileReader(networkFile))) {
            String line = br.readLine(); // Skip header line
            while ((line = br.readLine()) != null) {
                String[] stationInstance = line.split(",");
                // Parse CSV values. Indexes are based on the CSV format provided
                LineCode lineCode = LineCode.valueOf(stationInstance[0]);
                StationCode stationCode = StationCode.valueOf(stationInstance[2]);
                MTRStation station;

                // first assign value to the networkMap
                if (!networkMap.containsKey(lineCode)) {
                    List<StationCode> stationsList = new ArrayList<>();
                    stationsList.add(stationCode);
                    networkMap.put(lineCode, stationsList);
                } else {
                    if (!networkMap.get(lineCode).contains(stationCode)) {
                        networkMap.get(lineCode).add(stationCode);
                    }
                }

                // decide if create new one or insert the new linecode to existing station
                if (mtrStations.containsKey(stationCode)) {
                    // simply get the station from networkMap, and insert the line to the station instance
                    station = mtrStations.get(stationCode);
                    station.getLineCodeList().add(lineCode);
                } else {
                    // create a new MTRStation
                    List<LineCode> lineCodeList = new ArrayList<>();
                    lineCodeList.add(lineCode);
                    int stationId = Integer.parseInt(stationInstance[3]);
                    double lat = Double.parseDouble(stationInstance[7]);
                    double lng = Double.parseDouble(stationInstance[8]);

                    station = MTRStation.builder()
                            .stationId(stationId)
                            .currentWaitingPassengersNum(0)
                            .lng(lng)
                            .lat(lat)
                            .stationCode(stationCode)
                            .lineCodeList(lineCodeList)
                            .routeMap(new HashMap<>())
                            .adjacentStationETA(new HashMap<>())
                            .platformQueues(new HashMap<>())
                            .interchangingPassengers(new ArrayDeque<>())
                            .exitingPassengers(new ArrayList<>())
                            .passengerCapacity(Integer.MAX_VALUE)
                            .exits(new HashMap<>())
                            .enteredPassengersCount(new HashMap<>())
                            .logEnteredPassengersCount(
                                    config.getProperty("log.multimodal.passengerWaitCount").equals("on"))
                            .build();
                    loadExitData(station);
                    mtrStations.put(stationCode, station);
                }
            }
        } catch (IOException e) {
            LOGGER.error("IOException encountered at loading network basic information files. File path is {}",
                    inputFilePath);
        }
    }

    /**
     * loads the exits of a station to the MTRStation instance. Each exit is represented using a MTRStationExit class,
     * containing the network node data, exit code, and the corresponding station code
     *
     * @param station the station we want to load exit data
     */
    private void loadExitData(MTRStation station) {
        String csvFileName = System.getProperty("user.dir")
                + File.separator + config.getProperty("file.mtr.StationExits");
        InputStream inputStream = CSVReader.class.getClassLoader().getResourceAsStream(csvFileName);
        if (inputStream != null) {
            String line = "";
            String csvSplitBy = ","; // CSV separator

            try (BufferedReader br = new BufferedReader(new InputStreamReader(inputStream))) {

                // Read the header and ignore it
                br.readLine();

                while ((line = br.readLine()) != null) {
                    // Split by comma
                    String[] data = line.split(csvSplitBy);

                    // Assuming that the Name-Exit information is the first element
                    String nameExit = data[0];
                    String[] parts = nameExit.split("-");

                    // Extracting the station code and the exit name
                    StationCode stationCode = StationCode.valueOf(parts[0]);
                    String exitName = parts[1];

                    // extract coordinate data
                    double lng = Double.parseDouble(data[1]);
                    double lat = Double.parseDouble(data[2]);

                    MTRStationExit exit = new MTRStationExit();
                    exit.setStationCode(stationCode);
                    exit.setExitName(exitName);
                    exit.setExitNode(NetworkUtils.getNearestNode(this.networkV2.network, new Coord(lng, lat)));
                    station.getExits().put(exitName, exit);
                }

            } catch (IOException e) {
                LOGGER.error("IOException encountered at loading railway station exit data. File path is {}",
                        csvFileName);
            }
        } else {
            LOGGER.error("Railway exit data file cannot be read.");
        }


    }

    /**
     * Processing incoming passengers, handle transfer passengers, and process leaving passengers from each station
     * Since passengers comes in as a list, at each call, this function analyzes which stations passengers should call
     * for enterStation() using a map with StationCode as Key and List<Passenger> as value. Then, it checks each station
     * for passengers qualified for interchanging, filling them into the map too.
     * After sending the map value to each station, it collects passenger leaving the system from each station, merges
     * results and return all passengers that leave the railway system.
     *
     * @param incomingPassengers a list of new passengers
     * @return leavingPassengers The passengers leaving MTRNetwork
     */
    public List<Passenger> passengerUpdate(List<Passenger> incomingPassengers) {
        // 1. Insert passengers that just enters MTR Service Network to the platform queue
        // Construct a Station-List<Passenger> map and send list to each station
        Map<StationCode, List<Passenger>> incomingPassengerMap = new HashMap<>();
        incomingPassengers.forEach(passenger -> {
            StationCode enterStation = passenger.getMtrEnterStationQueue().poll();
            if (!incomingPassengerMap.containsKey(enterStation)) {
                // If it doesn't contain the key, create a new list for this station code.
                incomingPassengerMap.put(enterStation, new ArrayList<>());
            }
            incomingPassengerMap.get(enterStation).add(passenger);
            this.passengerInNetwork.put(passenger.getPassengerId(), passenger);
        });
        // TODO: add enter MTR time and leave MTR time

        // 2. Passenger takes some time to transfer, use a queue to simulate transfer as a FIFO process
        // Check if passengers in the queue have finished walking, insert qualified passengers to the correct queue
        // Check if there are interchanging passengers in this.passengerInNetwork
        this.mtrStations.forEach((stationCode, mtrStation) -> {
            // TODO: find more elegant ways to poll the queue
            // TODO: handle TST <-> ETS and CEN <-> HOK, maybe use a virtual line
            mtrStation.getInterchangingPassengers().forEach(passenger -> {
                // decrement walking time first
                // TODO: increment passenger waiting time to statistics here
                passenger.setRemainingInterchangeWalkingTime(
                        passenger.getRemainingInterchangeWalkingTime() - this.deltaT);
                TravelRecord tempTravelRecord = passenger.getMtrTravelRecord();
                tempTravelRecord.setInterchangeTime(tempTravelRecord.getInterchangeTime() +
                        passenger.getRemainingInterchangeWalkingTime());
                // if finished walking, let passenger re-enter queue for next target station
                if (passenger.getRemainingInterchangeWalkingTime() <= 0) {
                    // passenger finished walking in station, ready to enter the next queue
                    // poll the interchangeStationQueue plan to know which station to enter the interchange passengers
                    // simulate interchange as a re-enter process
                    if (!incomingPassengerMap.containsKey(passenger.getMtrCurrentStation())) {
                        // If it doesn't contain the key, create a new list for this station code.
                        incomingPassengerMap.put(passenger.getMtrCurrentStation(), new ArrayList<>());
                    }
                    incomingPassengerMap.get(passenger.getMtrCurrentStation()).add(passenger);
                }
            });
            // Removing passengers that have finished interchanging from dequeue, until all passengers are still walking
            while (!mtrStation.getInterchangingPassengers().isEmpty()
                    && mtrStation.getInterchangingPassengers().peek().getRemainingInterchangeWalkingTime() <= 0) {
                // since passengers walking for interchange follows a FIFO process, we can keep polling
//                Passenger interchangePassengerContainer = mtrStation.getInterchangingPassengers().poll();
//                incomingPassengerMap.get(interchangePassengerContainer.getCurrentStation())
//                        .add(interchangePassengerContainer);
                mtrStation.getInterchangingPassengers().poll();
            }
        });

        // new and interchange passenger both queue up for boarding, enterStation will handle queue polling
        // This is where passengers enter each station
        try {
            incomingPassengerMap.forEach((stationCode, passengers) ->
                    this.mtrStations.get(stationCode).enterStation(passengers, this.currentTime));

        } catch (NullPointerException e) {
            System.err.println(1);
        }

        // 3. retrieve each station's temp container for exiting passengers, and clean them.
        // get a copy of the exiting passengers and clear the list in each station, merge all exiting passengers
        List<Passenger> exitingPassengers = new ArrayList<>();
        this.mtrStations.forEach(((stationCode, mtrStation) -> {
            Map<LineCode, List<Passenger>> tempLeavingPassengers = mtrStation.leaveStation();
            for (Map.Entry<LineCode, List<Passenger>> entry : tempLeavingPassengers.entrySet()) {
                LineCode lineCode = entry.getKey();
                int numberOfLeavingPassengers = entry.getValue().size();

                // Check if the key exists in the networkPersonTimeMap
                if (this.mtrStatistics.getNetworkPersonTimeMap().containsKey(lineCode)) {
                    // Key exists, add to the existing count
                    this.mtrStatistics.getNetworkPersonTimeMap().put(lineCode,
                            this.mtrStatistics.getNetworkPersonTimeMap().get(lineCode) + numberOfLeavingPassengers);
                } else {
                    // Key does not exist, create and set the count
                    this.mtrStatistics.getNetworkPersonTimeMap().put(lineCode, numberOfLeavingPassengers);
                }
            }
            exitingPassengers.addAll(
                    tempLeavingPassengers.values().stream()
                            .flatMap(List::stream)
                            .collect(Collectors.toList()));
        }));
        exitingPassengers.forEach(passenger -> {
            passengerInNetwork.remove(passenger.getPassengerId());
            passenger.setLeaveMTRTime(this.currentTime);
        });

        // Return the exiting passengers that will exit the MTR system
        // TODO: use multiple exits
        return exitingPassengers;
    }

    /**
     * Updates the state of all running trains within the train system.
     * This method performs several key operations to update the status of trains:
     * 1. Dispatches new trains as necessary using a factory pattern, which manages the train dispatching schedule.
     * 2. Updates the Estimated Time of Arrival (ETA) and boarding status for each train in the system.
     * 3. Progresses the trains along their routes, updating current and next stations as required.
     * 4. Handles the boarding process for trains at stations, loading and unloading passengers.
     * 5. Removes trains from the running list once they have reached their terminal station and completed unloading
     */
    public void trainUpdate() {

        // Dispatch new trains using a factory, factory manages train dispatching schedule, returns new trains
        this.runningTrains = this.trainFactory.dispatchTrain(this.runningTrains);
        // ETA and boarding status update and arrival update for each train
        for (Map<StationCode, ArrayDeque<MTRTrain>> lineMap : runningTrains.values()) { // get each line
            for (ArrayDeque<MTRTrain> trainsQueue : lineMap.values()) { // get each direction
                for (MTRTrain train : trainsQueue) { // get each train
                    train.setCurrentTime(this.currentTime);
                    // TODO: 考虑一下deltaT很大的问题，把时间差传给updateBoardingStatus
                    if (train.getStatus() == PublicVehicleStatus.BOARDING) { // boarding process
                        // decrement remaining boarding timer
                        train.setRemainingBoardingTime(train.getRemainingBoardingTime() - this.deltaT);

                        // if train finished boarding, switch back to running
                        if (train.getRemainingBoardingTime() <= 0) { // switch train back to running
                            train.updateBoardingStatus(false, this.mtrStations, 0 - train.getRemainingBoardingTime());
                        } else {
                            // As current train is still available for boarding, execute passenger load/unload
                            // since there might be new passengers coming into queue
                            try {
                                this.mtrStations.get(train.getCurrentStation()).boardPassengers(train, this.currentTime);
                            } catch (NullPointerException e) {
                                LOGGER.error("Train should be able to board at {}, but NullPointerException catched",
                                        train.getCurrentStation());
                            }
                        }
                    } else { // running process
                        int newETA = train.getETA() - this.deltaT; // decrement train
                        train.setETA(newETA);
                        if (newETA <= 0) { // Switch to boarding
                            train.updateBoardingStatus(true, this.mtrStations, 0 - newETA);
                        }
                    }
                }
            }
        }

        // Destroy trains if it has reached terminal station and after load/unload
        this.runningTrains.forEach(((lineCode, stationCodeArrayDequeMap) ->
                stationCodeArrayDequeMap.forEach((stationCode, mtrTrains) -> {
                    while (!mtrTrains.isEmpty()) {
                        MTRTrain train = mtrTrains.peek();
                        if (train != null && train.getStatus() == PublicVehicleStatus.FINISHED) {
                            // train has reached terminal
                            mtrTrains.poll();
                        } else {
                            break;
                        }
                    }
                })));
    }

    /**
     * Update time related information
     */
    public void timeUpdate() {
        this.currentTime += this.deltaT;
    }

    public void logStationAccessRecord() {

        ObjectMapper objectMapper = new ObjectMapper();
        ObjectNode rootNode = objectMapper.createObjectNode();

        this.mtrStations.forEach((stationName, station) -> {
            ObjectNode stationNode = objectMapper.createObjectNode();

            station.getEnteredPassengersCount().forEach((time, count) -> {
                stationNode.put(time.toString(), count);
            });

            rootNode.set(stationName.name(), stationNode);
        });

        try {
            String fileName = System.getProperty("user.dir")
                    + File.separator
                    + config.getProperty("log.multimodal.passengerWaitCount.directory")
                    + config.getProperty("log.multimodal.passengerWaitCount.MTRName");
            objectMapper.writerWithDefaultPrettyPrinter()
                    .writeValue(new File(fileName), rootNode);
            System.out.println("JSON file created successfully: " + fileName);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public void logNetworkPersonTimeMap() {
        if (this.mtrStatistics != null) {
            Map<LineCode, Integer> networkPersonTimeMap = mtrStatistics.getNetworkPersonTimeMap();
            if (networkPersonTimeMap != null && !networkPersonTimeMap.isEmpty()) {
                StringBuilder mapAsString = new StringBuilder("Network Person Time Map:\n");
                networkPersonTimeMap.forEach((lineCode, count) ->
                        mapAsString.append(lineCode).append(": ").append(count).append("\n"));
                LOGGER.info(mapAsString.toString());
            } else {
                LOGGER.info("Network Person Time Map is empty or null.");
            }
        } else {
            LOGGER.info("MTRStatistics is null.");
        }
    }
    // TODO: add statistics update

    public List<Passenger> mtrSimulateStep(List<Passenger> incomingPassengers) {
        List<Passenger> exitingPassengers = passengerUpdate(incomingPassengers);
        trainUpdate();
        timeUpdate();
        if (config.getProperty("log.MTR.trainLog").equals("on")) {
            SimUtil.logTrainStatus(currentTime, runningTrains);
        }
        return exitingPassengers;
    }

}
