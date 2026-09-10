package EntityModule.Facilities;

import DataModule.Statistics.BusStatistics;
import EntityModule.Demand.Passenger;
import EntityModule.Transportation.Bus;
import EntityModule.Transportation.BusFactory;
import EntityModule.Transportation.PublicVehicleStatus;
import EntityModule.Transportation.Vehicle;
import MainFunction.Simulator;
import OSMModule.NetworkV2;
import PricingModule.PricingService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.Getter;
import lombok.Setter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.core.network.NetworkUtils;

import java.io.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Setter
@Getter
public class BusNetwork {

    /**
     * logger of bus network
     */
    private static final Logger LOGGER = LogManager.getLogger(BusNetwork.class);

    /**
     * road network
     */
    public NetworkV2 networkV2;

    /**
     * current time
     */
    private int currentTime;

    /**
     * config profile
     */
    public static Properties config;

    /**
     * data keeper of all BusStation. key is the String name of a station, value is instance of BusStation
     */
    private Map<String, BusStation> busStationMap;

    /**
     * data keeper of all running buses in the network. key is routeId of each bus, value is ArrayDeque of buses running
     * on that route, which is easier for enqueue and dequeue
     */
    private Map<String, ArrayDeque<Bus>> runningBuses;

    /**
     * passengers that are using bus service
     */
    private ConcurrentHashMap<Integer, Passenger> passengerInNetwork;

    /**
     * default car number of a link
     */
    private static final double DEFAULT_LINE_CAR_NUMBER = 20;

    /**
     * same as car module, map of link id to number of vehicles on it
     */
    private Map<String, Integer> linkWithRunningBusNumber = new HashMap<>();

    /**
     * same as car module, map of link id to vehicles on it
     */
    private Map<String, List<Vehicle>> linkWithRunningBus = new HashMap<>();

    /**
     * factory for creating new buses
     */
    private BusFactory busFactory;

    /**
     * same as global deltaT, time step of simulation
     */
    private int deltaT;

    /**
     * the global speed update interval of road network
     */
    private final int speedUpdateInterval;

    /**
     * the time elapsed after last speed update
     */
    private int elapsedTimeAfterLastUpdate;

    /**
     * statistics for bus network
     */
    private BusStatistics busStatistics;

    /**
     * pricing service for bus network
     */
    private PricingService pricingService;

    public BusNetwork(Properties props, NetworkV2 networkV2, PricingService pricingService) {
        config = props;
        this.networkV2 = networkV2;
        this.currentTime = 0;
        this.deltaT = Integer.parseInt(this.config.getProperty("simulation.deltaT"));
        this.busStationMap = new HashMap<>();
        this.runningBuses = new HashMap<>();
        this.passengerInNetwork = new ConcurrentHashMap<>();
        this.speedUpdateInterval = Integer.parseInt(this.config.getProperty("simulation.speedUpdateInterval"));
//        loadNetwork();
        loadBusNetwork();
        this.busFactory = new BusFactory(config, this.busStationMap, networkV2);
        this.busStatistics = new BusStatistics(new HashMap<>());
        this.pricingService = pricingService;
        initializeRunningBuses();

    }

    /**
     * helper method to create the road network
     */
    @Deprecated
    public void loadNetwork() {
        this.networkV2 = new NetworkV2();
        this.networkV2.read(System.getProperty("user.dir")
                + File.separator + config.getProperty("file.roadnetwork"));
    }

    /**
     * helper method to create the bus station network
     */
    public void loadBusNetwork() {
        ObjectMapper objectMapper = new ObjectMapper();
        try {
            // Assuming the JSON is in a file named 'stations.json'
            JsonNode rootNode = objectMapper.readTree(new File(System.getProperty("user.dir")
                    + File.separator + config.getProperty("file.bus.networkTopology")));
            ArrayNode nodes = (ArrayNode) rootNode.get("nodes");
            for (JsonNode node : nodes) {
                BusStation station = BusStation.builder()
                        .stationName(node.get("id").asText())
                        .passengerCapacity(Integer.MAX_VALUE)
                        .stationId(0) // TODO: StationId is never used
                        .currentWaitingPassengersNum(0)
                        .lng(Double.parseDouble(node.get("lng").asText()))
                        .lat(Double.parseDouble(node.get("lat").asText()))
                        .interchangingPassengers(new ArrayDeque<>())
                        .exitingPassengers(new ArrayList<>())
                        .exitingPassengerMap(new HashMap<>())
                        .busRouteRandom(new Random())
                        .enteredPassengersCount(new HashMap<>())
                        .logEnteredPassengersCount(
                                config.getProperty("log.multimodal.passengerWaitCount").equals("on"))
                        .build();

                // Initialize stationPlatform with an empty map
                station.setStationPlatform(new HashMap<>());
                station.setBusNode(NetworkUtils.
                        getNearestNode(networkV2.network, new Coord(station.getLng(), station.getLat())));
                this.busStationMap.put(node.get("id").asText(), station);
            }
        } catch (IOException e) {
            LOGGER.error("Error reading JSON file for loading station data: ", e);
        }
    }

    /**
     * helper method to initialize the map of routes to its corresponding running bus instances
     */
    public void initializeRunningBuses() {
        String fileName = System.getProperty("user.dir")
                + File.separator + config.getProperty("file.bus.busRouteIds");
        try (BufferedReader reader = new BufferedReader(new FileReader(fileName))) {
            String line;
            while ((line = reader.readLine()) != null) {
                // Remove commas and any unwanted whitespace
                String processedLine = line.trim().replace(",", "");

                // Use processed string as key in the map and initialize with 0 for this example
                this.runningBuses.put(processedLine, new ArrayDeque<>());
            }
        } catch (IOException e) {
            LOGGER.error("Error reading txt file for loadig bus routes: " + e);
        }
    }

    /**
     * Processing incoming passengers, handle transfer passengers, and process leaving passengers from each station
     * Since passengers comes in as a list, at each call, this function analyzes which stations passengers should call
     * for enterStation() using a map with String name as Key and List<Passenger> as value. Then, it checks each station
     * for passengers qualified for interchanging, filling them into the map too.
     * After sending the map value to each station, it collects passenger leaving the system from each station, merges
     * results and return all passengers that leave the railway system.
     *
     * @param incomingPassengers a list of new passengers
     * @return leavingPassengers The passengers leaving MTRNetwork
     */
    public List<Passenger> passengerUpdate(List<Passenger> incomingPassengers) {
        // Insert passengers that just entered bus network to each station's queue
        Map<String, List<Passenger>> incomingPassengerMap = new HashMap<>();
        incomingPassengers.forEach(passenger -> {
            String enterStation = passenger.getBusEnterStationQueue().poll();
            if (!incomingPassengerMap.containsKey(enterStation)) {
                incomingPassengerMap.put(enterStation, new ArrayList<>());
            }
            incomingPassengerMap.get(enterStation).add(passenger);
            this.passengerInNetwork.put(passenger.getPassengerId(), passenger);
        });

        // 2. Unlike MTR, bus passenger getting off can directly queue for the next bus on the same platform
        // TODO: see if we can use stationName instead of getCurrentStation, and do the same for MTR
        this.busStationMap.forEach((stationName, busStation) -> {
            busStation.getInterchangingPassengers().forEach(passenger -> {
                if (!incomingPassengerMap.containsKey(passenger.getBusCurrentStation())) {
                    incomingPassengerMap.put(passenger.getBusCurrentStation(), new ArrayList<>());
                }
                incomingPassengerMap.get(passenger.getBusCurrentStation()).add(passenger);
            });
        });
        // Now everyone has been cleared out of interchange queue and ready for re-enter, clear the interchange queue
        this.busStationMap.forEach((stationName, busStation) -> {
            busStation.getInterchangingPassengers().clear();
        });
        incomingPassengerMap.forEach((stationName, passengers) -> {
            this.busStationMap.get(stationName).enterStation(passengers, this.currentTime);
        });

        // 3. collect each station's temp container for exiting passengers and clean the temp container
        List<Passenger> exitingPassengers = new ArrayList<>();
        this.busStationMap.forEach((stationName, busStation) -> {
            Map<String, List<Passenger>> tempLeavingPassengers = busStation.leaveStation();
            for (Map.Entry<String, List<Passenger>> entry : tempLeavingPassengers.entrySet()) {
                String routeId = entry.getKey();
                int numberOfLeavingPassengers = entry.getValue().size();

                // Check if the key exists in the networkPersonTimeMap
                if (this.busStatistics.getNetworkPersonTimeMap().containsKey(routeId)) {
                    // Key exists, add to the existing count
                    this.busStatistics.getNetworkPersonTimeMap().put(routeId,
                            this.busStatistics.getNetworkPersonTimeMap().get(routeId) + numberOfLeavingPassengers);
                } else {
                    // Key does not exist, create and set the count
                    this.busStatistics.getNetworkPersonTimeMap().put(routeId, numberOfLeavingPassengers);
                }
            }
            exitingPassengers.addAll(
                    tempLeavingPassengers.values().stream()
                    .flatMap(List::stream)  // Convert each list of passengers into a stream and flatten
                    .collect(Collectors.toList()));
        });
        exitingPassengers.forEach(passenger -> {
            passengerInNetwork.remove(passenger.getPassengerId());
            passenger.setLeaveBusTime(this.currentTime);
        });

        return exitingPassengers;
    }

    /**
     * Updates the state of all running buses within the train system.
     * This method performs several key operations to update the status of trains:
     * 1. Dispatches new bus as necessary using a factory pattern, which manages the bus dispatching schedule.
     * 2. Depending on bus status, update remaining boarding time or move bus on map.
     * 3. Handles the boarding process for buses at stations, loading and unloading passengers.
     * 4. Removes trains from the running list once they have reached their terminal station and completed unloading
     * i.e. buses in FINISHED status will be removed
     */
    public void busUpdate() {
        // Dispatch new buses using a factory, which manages bus dispatch schedule, returns new buses
        this.runningBuses = this.busFactory.dispatchBus(this.runningBuses, this.currentTime);

        this.runningBuses.forEach((routeId, buses) -> {
            for (Bus bus : buses) {
                if (bus.getStatus() == PublicVehicleStatus.BOARDING) { // currently boarding
                    bus.setRemainingBoardingTime(bus.getRemainingBoardingTime() - this.deltaT);

                    // if bus finished boarding, load the plan to next station and switch back to !boarding
                    if (bus.getRemainingBoardingTime() <= 0) {
//                        // modify current station to next station
//                        bus.setCurrentStation(bus.getNextStation());
                        // also move nextStation forward
                        bus.prepareBus();
                    } else {
                        // As current bus is still available for boarding, execute passenger load/unload
                        // since there might be new passengers coming into queue
                        try {
                            this.busStationMap.get(bus.getCurrentStation()).boardPassengers(bus, this.currentTime);
                        } catch (NullPointerException e) {
                            LOGGER.error("Bus should be able to board at {}, but experienced NullPointerException",
                                    bus.getCurrentStation());
                        }
                    }
                } else if (bus.getStatus() == PublicVehicleStatus.RUNNING) {
                    // move bus on the network
                    bus.moveBus(this.deltaT, this.currentTime);
                }

            }
        });

        // Destroy buses if bus is in FINISHED status. Finished will only be marked if boarding time is zero and
        // reached terminal station
        this.runningBuses.forEach((route, buses) -> {
            while (!buses.isEmpty()) {
                Bus bus = buses.peek();
                if (bus != null && bus.getStatus() == PublicVehicleStatus.FINISHED) {
                    // remove the bus that has finished trip
                    buses.poll();
                } else {
                    // all buses in the current route are not finished
                    break;
                }
            }
        });
    }

    /**
     * speed update module of bus. reads each running bus' current link information, collect info and compute new speed of each link
     */
    public void speedUpdate() {
        // FIXME: in future versions, bus should be assigned more weight in speed computation than cars
        analyseBusInLinks();

        for (Map.Entry<String, Integer> link : linkWithRunningBusNumber.entrySet()) {
            Link networdkLink = networkV2.network.getLinks().get(Id.createLinkId(link.getKey()));
            double updateSpeed = networdkLink.getFreespeed() * (1 - Math.min(link.getValue() / DEFAULT_LINE_CAR_NUMBER, 0.5));
            // 对每一辆车更新速度，道路的freeSpeed不更新
            linkWithRunningBus.get(link.getKey()).forEach(bus -> {
                bus.setSpeed(updateSpeed);
            });
        }
    }

    private void analyseBusInLinks() {
        linkWithRunningBusNumber = new HashMap<>();
        linkWithRunningBus = new HashMap<>();
        this.runningBuses.forEach((routeId, buses) -> {
            buses.forEach(bus -> {
                if (bus.getCurrentLink() != null && bus.getStatus() == PublicVehicleStatus.RUNNING) {
                    // Bus routing has exceptions "shortTrip", which will be activated when there does not exist the shortest path in database
                    // and node plan can not be generated. Thus, we directly check if bus currentNode is not null furst
                    Link link = bus.getCurrentLink();
                    if (!linkWithRunningBusNumber.containsKey(link.getId().toString())) {
                        linkWithRunningBusNumber.put(link.getId().toString(), 1);
                            List<Vehicle> linkWithlinkWithRunningCarList = new ArrayList<>();
                            linkWithlinkWithRunningCarList.add(bus);
                            linkWithRunningBus.put(link.getId().toString(), linkWithlinkWithRunningCarList);
                    } else {
                        linkWithRunningBusNumber.put(link.getId().toString(),
                                linkWithRunningBusNumber.get(link.getId().toString()) + 1);
                        List<Vehicle> linkWithRunningCarList = linkWithRunningBus.get(link.getId().toString());
                        linkWithRunningCarList.add(bus);
                        linkWithRunningBus.put(link.getId().toString(), linkWithRunningCarList);
                    }
                }
            });
        });
    }

    /**
     * Update time related information
     */
    public void timeUpdate() {
        this.currentTime += this.deltaT;
        this.elapsedTimeAfterLastUpdate += this.deltaT;
        this.busFactory.timeUpdate();
    }

    public void writeBusStatusToCsv() {
        try (FileWriter fileWriter = new FileWriter(System.getProperty("user.dir")
                + File.separator + config.getProperty("file.bus.busFlowOutputFileDir"), true);
             PrintWriter printWriter = new PrintWriter(fileWriter)) {
            this.runningBuses.forEach((s, buses) -> {
                for (Bus bus : buses) {
                    String csvLine = String.format("%s,%s,%f,%f,%s,%s,%s%n", this.currentTime, bus.getId(),
                            bus.getLng(), bus.getLat(), "Bus", bus.getStatus().name(), bus.getPassengerOnBoardSize());
                    printWriter.print(csvLine);
                }
            });
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public void logNetworkPersonTimeMap() {
        if (this.busStatistics != null) {
            Map<String, Integer> networkPersonTimeMap = this.busStatistics.getNetworkPersonTimeMap();
            if (networkPersonTimeMap != null && !networkPersonTimeMap.isEmpty()) {
                StringBuilder mapAsString = new StringBuilder("Bus Network Person Time Map:\n");
                networkPersonTimeMap.forEach((lineCode, count) ->
                        mapAsString.append(lineCode).append(": ").append(count).append("\n"));
                LOGGER.info(mapAsString.toString());
            } else {
                LOGGER.info("Bus Network Person Time Map is empty or null.");
            }
        } else {
            LOGGER.info("BusStatistics is null.");
        }
    }

    public void logStationAccessRecord() {

        ObjectMapper objectMapper = new ObjectMapper();
        ObjectNode rootNode = objectMapper.createObjectNode();

        this.busStationMap.forEach((stationName, station) -> {
            ObjectNode stationNode = objectMapper.createObjectNode();

            station.getEnteredPassengersCount().forEach((time, count) -> {
                stationNode.put(time.toString(), count);
            });

            rootNode.set(stationName, stationNode);
        });

        try {
            String fileName = System.getProperty("user.dir")
                    + File.separator
                    + config.getProperty("log.multimodal.passengerWaitCount.directory")
                    + config.getProperty("log.multimodal.passengerWaitCount.busName");
            objectMapper.writerWithDefaultPrettyPrinter()
                    .writeValue(new File(fileName), rootNode);
            System.out.println("JSON file created successfully: " + fileName);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public List<Passenger> busSimulateStep(List<Passenger> incomingPassengers) {
        List<Passenger> exitingPassengers = passengerUpdate(incomingPassengers);
        busUpdate();
        if (this.elapsedTimeAfterLastUpdate >= this.speedUpdateInterval) {
            speedUpdate();
            this.elapsedTimeAfterLastUpdate -= this.speedUpdateInterval;
        }
        timeUpdate();
        return exitingPassengers;
    }
}
