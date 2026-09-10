package Utils;

import EntityModule.Demand.Passenger;
import EntityModule.Facilities.BusNetwork;
import EntityModule.Facilities.LineCode;
import EntityModule.Facilities.StationCode;
import EntityModule.Transportation.*;
import MainFunction.Simulator;
import MainFunction.SmartSimLauncher;
import OSMModule.NetworkV2;
import PricingModule.PricingService;
import RoutingModule.BusTravelPlan;
import RoutingModule.MTRTravelPlan;
import RoutingModule.MTRTravelPlanMaker;
import RoutingModule.TravelPlan;
import ServiceModule.PrivateCarService;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import lombok.Getter;
import lombok.Setter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.bson.Document;
import org.json.JSONArray;
import org.json.JSONObject;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Node;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static MainFunction.Simulator.DEFAULT_SPEED;
//import static MainFunction.Simulator.networkV2;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.in;
import static java.time.LocalTime.now;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/9/12 22:44
 */
@Setter
@Getter
public class SimUtil {

    private static final Logger LOGGER = LogManager.getLogger(SimUtil.class);

    private static Properties config;

    /**
     * 赤道半径（单位：米）
     */
    private static final double EQUATOR_RADIUS = 6378137;

    private static final double east_lng = 113.846;

    private static final double west_lng = 114.375;

    private static final double south_lat = 22.190;

    private static final double north_lat = 22.575;

    private static final double DEFAULT_LINE_CAR_NUMBER = 20;

    private static final double CAR_LENGTH = 5.1;

    // BPR function constants
    private static final double BPR_ALPHA = 0.15;
    private static final double BPR_BETA = 4.0;

    // Speed calculation method switch (true for BPR, false for original)
    private static final boolean USE_BPR_SPEED_CALCULATION = false;

    private static final List<Double> center = Arrays.asList((east_lng + west_lng) / 2, (north_lat + south_lat) / 2);

    private static final double radius =
            Math.max(Math.abs(east_lng - west_lng) / 2, Math.abs(north_lat - south_lat) / 2);

    public static final int side = 400;

    private static final double interval = 2 * radius / side;

    private static MongoCollection<Document> collection;

    private static MongoClient mongoClient;

    private static int busIdCounter = 0;

    private static int railIdCounter = 0;

    private static Random transitGeneratorRandom = new Random();

    private static List<String> busStationNameList;

    private static final StationCode[] railStationCodes = StationCode.values();

    private static JSONObject jsonData = new JSONObject();

    public static long jsonReadTime = 0;

    public static long databaseReadTime = 0;

    public static ExecutorService databaseExecutor;

    public static int currentIteration;

    /** Crossing-event aggregation used for fidelity validation. */
    private static final LinkFlowRecorder LINK_FLOW_RECORDER = new LinkFlowRecorder();

    /** Order-event and vehicle-state statistics for taxi service validation. */
    private static TaxiKpiRecorder taxiKpiRecorder = new TaxiKpiRecorder();

    /** Bus-demand ingestion accounting; prevents missing Mongo routes from being silent. */
    private static final AtomicLong busDemandRawRecords = new AtomicLong();
    private static final AtomicLong busDemandRoutedRecords = new AtomicLong();
    private static final AtomicLong busDemandMissingPlans = new AtomicLong();
    private static final AtomicLong busDemandFailedTasks = new AtomicLong();

    public static void resetLinkFlowRecorder() {
        LINK_FLOW_RECORDER.clear();
    }

    public static void resetTaxiKpiRecorder() {
        taxiKpiRecorder = new TaxiKpiRecorder();
    }

    public static void resetBusDemandAudit() {
        busDemandRawRecords.set(0L);
        busDemandRoutedRecords.set(0L);
        busDemandMissingPlans.set(0L);
        busDemandFailedTasks.set(0L);
        busIdCounter = 0;
    }

    public static long getBusDemandRawRecords() {
        return busDemandRawRecords.get();
    }

    public static long getBusDemandRoutedRecords() {
        return busDemandRoutedRecords.get();
    }

    public static long getBusDemandMissingPlans() {
        return busDemandMissingPlans.get();
    }

    public static long getBusDemandFailedTasks() {
        return busDemandFailedTasks.get();
    }

    public static void writeBusDemandAuditCsv(int iteration) throws IOException {
        if (!"on".equalsIgnoreCase(config.getProperty("log.busDemandAudit", "on"))) {
            return;
        }
        Path output = Paths.get(System.getProperty("user.dir"),
                config.getProperty("log.busDemandAudit.directory", "Output"),
                iteration + "-" + config.getProperty(
                        "log.busDemandAudit.filename", "bus_demand_audit.csv"));
        Path parent = output.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        long raw = busDemandRawRecords.get();
        long routed = busDemandRoutedRecords.get();
        long missing = busDemandMissingPlans.get();
        long failed = busDemandFailedTasks.get();
        try (BufferedWriter writer = Files.newBufferedWriter(output)) {
            writer.write("raw_input_records,routed_records,missing_route_plan_records,failed_batch_tasks,accounting_difference");
            writer.newLine();
            writer.write(raw + "," + routed + "," + missing + "," + failed + ","
                    + (raw - routed - missing));
            writer.newLine();
        }
    }

    public static void recordTaxiArrival(Passenger passenger) {
        taxiKpiRecorder.recordArrival(passenger);
    }

    public static void recordTaxiMatched(Passenger passenger, long matchTimeSeconds) {
        taxiKpiRecorder.recordMatched(passenger, matchTimeSeconds);
    }

    public static void recordTaxiPickedUp(Passenger passenger, double pickupTimeSeconds) {
        taxiKpiRecorder.recordPickedUp(passenger, pickupTimeSeconds);
    }

    public static void recordTaxiPickedUp(long orderId, double pickupTimeSeconds) {
        taxiKpiRecorder.recordPickedUp(orderId, pickupTimeSeconds);
    }

    public static void recordTaxiTimedOut(Passenger passenger, long timeoutTimeSeconds) {
        taxiKpiRecorder.recordTimedOut(passenger, timeoutTimeSeconds);
    }

    public static void recordTaxiVehicleSnapshot(Iterable<? extends Car> vehicles,
                                                 long durationSeconds) {
        taxiKpiRecorder.recordVehicleSnapshot(vehicles, durationSeconds);
    }

    public static TaxiKpiRecorder.TaxiKpiSummary getTaxiKpiSummary() {
        return taxiKpiRecorder.snapshot();
    }

    public static void writeTaxiKpiCsv(int iteration, long startSeconds,
                                       long endSeconds) throws IOException {
        if (!"on".equalsIgnoreCase(config.getProperty("log.taxiKpi", "off"))) {
            return;
        }
        String directory = config.getProperty("log.taxiKpi.directory", "Output");
        java.nio.file.Path outputDirectory = Paths.get(System.getProperty("user.dir"), directory);
        String summaryFilename = config.getProperty(
                "log.taxiKpi.summary.filename", "taxi_kpi_summary.csv");
        String hourlyFilename = config.getProperty(
                "log.taxiKpi.hourly.filename", "taxi_kpi_hourly.csv");
        taxiKpiRecorder.writeCsv(
                outputDirectory.resolve(iteration + "-" + summaryFilename),
                outputDirectory.resolve(iteration + "-" + hourlyFilename),
                startSeconds, endSeconds);
    }

    /**
     * Records every directed link completed by a movement step. Recording and
     * final CSV writing stay centralized in SimUtil.
     */
    public static void recordLinkCrossings(VehicleMovement.StepResult movement, String vehicleClass) {
        if (!"on".equalsIgnoreCase(config.getProperty("log.linkFlow", "off"))) {
            return;
        }
        double measurementStart = Double.parseDouble(
                config.getProperty("simulation.tInitial", "0"));
        double measurementEnd = Double.parseDouble(
                config.getProperty("simulation.tEnd", "86400"));
        for (VehicleMovement.Crossing crossing : movement.getCrossings()) {
            if (crossing.getEventTimeSeconds() < measurementStart
                    || crossing.getEventTimeSeconds() >= measurementEnd) {
                continue;
            }
            LINK_FLOW_RECORDER.recordCrossing(
                    crossing.getEventTimeSeconds(), crossing.getLink(), vehicleClass);
        }
    }

    /** Records a routed segment that could not be resolved to MATSim links. */
    public static void recordUnresolvedLinkCrossing(double eventTimeSeconds,
                                                    String fromId, String toId,
                                                    String vehicleClass) {
        if (!"on".equalsIgnoreCase(config.getProperty("log.linkFlow", "off"))) {
            return;
        }
        double measurementStart = Double.parseDouble(
                config.getProperty("simulation.tInitial", "0"));
        double measurementEnd = Double.parseDouble(
                config.getProperty("simulation.tEnd", "86400"));
        if (eventTimeSeconds >= measurementStart && eventTimeSeconds < measurementEnd) {
            LINK_FLOW_RECORDER.recordUnresolved(
                    eventTimeSeconds, fromId, toId, vehicleClass);
        }
    }

    public static long getRecordedLinkCrossingCount() {
        return LINK_FLOW_RECORDER.getTotalCount();
    }

    public static void writeHourlyLinkFlowCsv(int iteration) throws IOException {
        if (!"on".equalsIgnoreCase(config.getProperty("log.linkFlow", "off"))) {
            return;
        }
        String directory = config.getProperty("log.linkFlow.directory", "Output");
        String filename = config.getProperty("log.linkFlow.filename", "hourly_link_flow.csv");
        java.nio.file.Path output = Paths.get(System.getProperty("user.dir"), directory,
                iteration + "-" + filename);
        LINK_FLOW_RECORDER.writeCsv(output);
        LOGGER.info("Wrote {} directed-link crossings to {}",
                LINK_FLOW_RECORDER.getTotalCount(), output.toAbsolutePath());
    }

    public static double calculateTravelPlanPrice(TravelPlan travelPlan) {
        return travelPlan.getTravelPrice().stream().reduce(Double::sum).orElse(Double.MAX_VALUE);
    }

    /**
     * SimUtil initializer block
     */
    static {
        config = loadConfig();
        // load ame list of bus stations
        busStationNameList = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new FileReader(System.getProperty("user.dir")
                + File.separator + config.getProperty("file.bus.busStationNames")))) {
            String line;
            while ((line = reader.readLine()) != null) {
                busStationNameList.add(line);
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
        mongoClient = MongoClients.create("mongodb://localhost:27016");
        collection = mongoClient.getDatabase("bus_least_interchange").getCollection("plan");

        // load bus passenger data
        try {
            String content = new String(Files.readAllBytes(Paths.get(System.getProperty("user.dir")
                    + File.separator + config.getProperty("file.bus.busPassengerInput"))));
            jsonData = new JSONObject(content);
        } catch (IOException e) {
            LOGGER.error("Error reading JSON file", e);
        }
        // for mongodb, I/O task
        databaseExecutor = Executors.newFixedThreadPool(2);
    }

    public static void shutdownDatabaseExecutor() {
        if (databaseExecutor != null && !databaseExecutor.isShutdown()) {
            // Prevent new tasks from being submitted
            databaseExecutor.shutdown();
            try {
                // Wait for tasks to complete execution for up to 60 seconds
                if (!databaseExecutor.awaitTermination(10, TimeUnit.SECONDS)) {
                    // Force shutdown if tasks did not finish in time
                    databaseExecutor.shutdownNow();
                    // Wait again for tasks to terminate
                    if (!databaseExecutor.awaitTermination(10, TimeUnit.SECONDS)) {
                        System.err.println("databaseExecutor did not terminate after forced shutdown.");
                    }
                }
            } catch (InterruptedException ie) {
                // If the current thread is interrupted, force shutdown
                databaseExecutor.shutdownNow();
                // Preserve the interrupt status
                Thread.currentThread().interrupt();
            }
        }
    }

    // Shutdown MongoDB resources by closing the MongoClient
    public static void shutdownMongoClient() {
        if (mongoClient != null) {
            mongoClient.close();
            System.out.println("MongoClient closed successfully.");
        }
    }

    // Shutdown all resources
    public static void shutdownMongoRelatives() {
        shutdownDatabaseExecutor();
        shutdownMongoClient();
    }

    public static Properties loadConfig() {

        try {
            String root = System.getProperty("user.dir");
            String FileName = "config.properties";
//            String filePath = root + File.separator + "CoreModule" + File.separator + "src" + File.separator + "main"
//                    + File.separator + "resources" + File.separator + FileName;
//            BufferedReader bufferedReader = new BufferedReader(new FileReader(filePath));
            String filePath = root + File.separator + FileName;
            BufferedReader bufferedReader = new BufferedReader(new FileReader(filePath));
            Properties props = new Properties();
            props.load(bufferedReader);
            return props;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

    }

    /**
     * 反余弦计算距离
     *
     * @param longitude1 第一个点的经度
     * @param latitude1  第一个点的纬度
     * @param longitude2 第二个点的经度
     * @param latitude2  第二个点的纬度
     * @return 返回距离，单位m
     */
    public static double getDistance(double longitude1, double latitude1, double longitude2, double latitude2) {
        // 将角度转换为弧度
        double radLat1 = Math.toRadians(latitude1);
        double radLon1 = Math.toRadians(longitude1);
        double radLat2 = Math.toRadians(latitude2);
        double radLon2 = Math.toRadians(longitude2);

        // 地球平均半径（单位：米）
        final double EARTH_RADIUS = 6378100;

        // 计算经纬度差值
        double diffLat = radLat2 - radLat1;
        double diffLon = radLon2 - radLon1;

        // 应用Haversine公式进行计算
        double a = Math.sin(diffLat / 2) * Math.sin(diffLat / 2)
                + Math.cos(radLat1) * Math.cos(radLat2) * Math.sin(diffLon / 2) * Math.sin(diffLon / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        double distance = EARTH_RADIUS * c;

        return distance;
    }

    public static double getDistance(Coord coord1, Coord coord2) {
        // 将角度转换为弧度
        double radLat1 = Math.toRadians(coord1.getY());
        double radLon1 = Math.toRadians(coord1.getX());
        double radLat2 = Math.toRadians(coord2.getY());
        double radLon2 = Math.toRadians(coord2.getX());

        // 地球平均半径（单位：米）
        final double EARTH_RADIUS = 6378100;

        // 计算经纬度差值
        double diffLat = radLat2 - radLat1;
        double diffLon = radLon2 - radLon1;

        // 应用Haversine公式进行计算
        double a = Math.sin(diffLat / 2) * Math.sin(diffLat / 2)
                + Math.cos(radLat1) * Math.cos(radLat2) * Math.sin(diffLon / 2) * Math.sin(diffLon / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        double distance = EARTH_RADIUS * c;

        return distance;
    }

    public static Map<Integer, List<Node>> storeNodeWithGridInfo(List<Node> nodesList) {
        Map<Integer, List<Node>> res = new HashMap<>();
        for (int i = 0; i < side * side; i++) {
            res.put(i, new ArrayList<>());
        }
        for (Node node : nodesList) {
            int nodeSide = getSide(node.getCoord().getY(), node.getCoord().getX());
            List<Node> tempRes = res.get(nodeSide);
            tempRes.add(node);
            res.put(nodeSide, tempRes);
        }
        return res;
    }

    public static Map<Integer, List<Node>> storeNodeWithGridInfo(Map<Id<Node>, ? extends Node> nodesList) {
        double lngMin = Double.MAX_VALUE;
        double latMin = Double.MAX_VALUE;
        double lngMax = Double.MIN_VALUE;
        double latMax = Double.MIN_VALUE;
        Map<Integer, List<Node>> res = new HashMap<>();
        for (int i = 0; i < side * side; i++) {
            res.put(i, new ArrayList<>());
        }
        // 获取当前数据集经纬度范围
        // for (Map.Entry<Id<Node>, ? extends Node> k : nodesList.entrySet()){
        // lngMin = Math.min(lngMin, k.getValue().getCoord().getX());
        // latMin = Math.min(latMin, k.getValue().getCoord().getY());
        // lngMax = Math.max(lngMax, k.getValue().getCoord().getX());
        // latMax = Math.max(latMax, k.getValue().getCoord().getY());
        // }
        // System.out.println(lngMin);
        // System.out.println(latMin);
        // System.out.println(lngMax);
        // System.out.println(latMax);
        nodesList.forEach((nodeId, node) -> {
            int nodeSide = getSide(node.getCoord().getY(), node.getCoord().getX());

            List<Node> tempRes = res.get(nodeSide);
            tempRes.add(node);
            res.put(nodeSide, tempRes);
        });
        return res;
    }

    public static int getSide(double lat, double lng) {
        int i, j;
        if (lat < center.get(1)) {
            i = (int) ((side / 2) - Math.ceil((center.get(1) - lat) / interval) + side % 2);
        } else {
            i = (int) ((side / 2) + Math.ceil((lat - center.get(1)) / interval) - 1);
        }
        if (lng < center.get(0)) {
            j = (int) ((side / 2) - Math.ceil((center.get(0) - lng) / interval) + side % 2);
        } else {
            j = (int) ((side / 2) + Math.ceil((lng - center.get(0)) / interval) - 1);
        }
        return i * side + j;
    }

    public static List<Passenger> randomBusPassengerGenerator(int size, int currentTime) {
        int nextCount = busIdCounter + size;
        List<Passenger> result = new ArrayList<>();
        Passenger passenger;
        while (busIdCounter < nextCount) {
            int firstIndex = transitGeneratorRandom.nextInt(busStationNameList.size());
            int secondIndex;
            do {
                secondIndex = transitGeneratorRandom.nextInt(busStationNameList.size());
            } while (secondIndex == firstIndex);
            String from = busStationNameList.get(firstIndex);
            String to = busStationNameList.get(secondIndex);
            BusTravelPlan tempTravelPlan = SimUtil.getBusTravelPlans(from, to);
            if (tempTravelPlan == null) {
                continue;
            }
            passenger = new Passenger(SmartSimLauncher.passengerCount.getAndIncrement(), from, to, tempTravelPlan);
            passenger.setEnterMTRTime(currentTime);
            result.add(passenger);
            busIdCounter++;
        }
        return result;
    }


    public static List<Passenger> randomRailTransitPassengerGenerator(int size, int currentTime,
                                                                      MTRTravelPlanMaker railTravelPlanMaker) {
        int nextCount = railIdCounter + size;
        List<Passenger> result = new ArrayList<>();
        Passenger passenger;
        int randomIndex1, randomIndex2;
        StationCode origin, destination;
        MTRTravelPlan tempMTRTravelPlan;
        while (railIdCounter < nextCount) {
            randomIndex1 = transitGeneratorRandom.nextInt(railStationCodes.length);
            origin = railStationCodes[randomIndex1];
            do {
                randomIndex2 = transitGeneratorRandom.nextInt(railStationCodes.length);
            } while (randomIndex1 == randomIndex2);
            destination = railStationCodes[randomIndex2];
            tempMTRTravelPlan = railTravelPlanMaker.getTravelPlan(origin, destination);
            passenger = new Passenger(SmartSimLauncher.passengerCount.getAndIncrement(), origin, destination, tempMTRTravelPlan);
            passenger.setEnterMTRTime(currentTime);
            result.add(passenger);
            railIdCounter++;
        }
        return result;

    }

    /**
     * Helper function to query data from bus least-interchange database
     *
     * @param fromStation name of origin station
     * @param toStation   name of destination station
     * @return the detailed BusTravelPlan instance between O-D
     */

    public static BusTravelPlan getBusTravelPlans(String fromStation, String toStation) {
        String fromTo = fromStation + "-->" + toStation;
        // Connect to the MongoDB server
        try {
            // Query the collection for a single document using the 'from_to' index
            Document doc = collection.find(eq("from_to", fromTo)).first();

            if (doc != null) {
                BusTravelPlan plan = new BusTravelPlan();

                // Map the MongoDB document to the BusTravelPlan class
                plan.setOriginStation(doc.getString("source"));
                plan.setDestinationStation(doc.getString("target"));
                plan.setStationSequence(doc.getList("path", String.class));

                // Handle the 'routes' field which is a list of lists
                Queue<List<String>> routeSequence = new LinkedList<>();
                @SuppressWarnings("unchecked") // Suppress unchecked cast warning, we are sure routes are String
                List<List<String>> routes = (List<List<String>>) (List<?>) doc.get("routes", List.class);
                if (routes != null) {
                    for (List<?> route : routes) {
                        @SuppressWarnings("unchecked") // Suppress unchecked cast warning
                        List<String> stringRoute = (List<String>) (List<?>) route;
                        routeSequence.add(stringRoute);
                    }
                }

                plan.setRouteSequence(routeSequence);
                return plan;
            }
        } catch (Exception e) {
            // FIXME: logger consumes too much memory
//            LOGGER.error("Error while loading bus travel plan: " + e);
        }
        return null;
    }

    /**
     * Another approach to query bus travel plan database based on batching
     *
     * @param fromToKeys a list of keys to be queried
     * @return the map of from-->to string to passenger BusTravelPlan
     */
    public static Map<String, BusTravelPlan> getBusTravelPlansBatch(List<String> fromToKeys) {
        // Remove duplicates
        List<String> uniqueKeys = fromToKeys.stream().distinct().collect(Collectors.toList());

        // Batch query
        List<Document> docs = collection.find(in("from_to", uniqueKeys)).into(new ArrayList<>());

        // Map documents to BusTravelPlans
        Map<String, BusTravelPlan> planMap = new HashMap<>();
        for (Document doc : docs) {
            BusTravelPlan plan = new BusTravelPlan();
            plan.setOriginStation(doc.getString("source"));
            plan.setDestinationStation(doc.getString("target"));
            plan.setStationSequence(doc.getList("path", String.class));

            Queue<List<String>> routeSequence = new LinkedList<>();
            @SuppressWarnings("unchecked")
            List<List<String>> routes = (List<List<String>>) (List<?>) doc.get("routes", List.class);
            if (routes != null) {
                for (List<?> route : routes) {
                    @SuppressWarnings("unchecked")
                    List<String> stringRoute = (List<String>) (List<?>) route;
                    routeSequence.add(stringRoute);
                }
            }
            plan.setRouteSequence(routeSequence);

            planMap.put(doc.getString("from_to"), plan);
        }

        return planMap;
    }

    /**
     * helper function for checking running trains within the system
     *
     * @param runningTrains the mapping of each line's each directions' trains
     */
    public static void printRunningTrains(Map<LineCode, Map<StationCode, ArrayDeque<MTRTrain>>> runningTrains) {
        // Iterate through the outer map
        for (Map.Entry<LineCode, Map<StationCode, ArrayDeque<MTRTrain>>> lineEntry : runningTrains.entrySet()) {
            LineCode line = lineEntry.getKey();
            Map<StationCode, ArrayDeque<MTRTrain>> stationMap = lineEntry.getValue();

            System.out.println("Line: " + line);

            // Iterate through the nested map
            for (Map.Entry<StationCode, ArrayDeque<MTRTrain>> stationEntry : stationMap.entrySet()) {
                StationCode station = stationEntry.getKey();
                ArrayDeque<MTRTrain> trains = stationEntry.getValue();

                System.out.println("\tDestination: " + station);

                // Print the deque of trains
                System.out.println("\t\tTrains to this station:");
                for (MTRTrain train : trains) {
                    System.out.println("\t\t\t" + train.getOriginStation() + "to" + train.getTerminalStation());
                }
            }
        }
    }

    //    public static List<Passenger> BusPassenger(int startTime, int endTime) {
//        int nextCount = 0;
//        List<Passenger> result = new ArrayList<>();
//        Passenger passenger;
//        String csvFile = "CoreModule/src/main/resources/Demand/bus_passenger_sorted.csv"; // 替换为你的文件路径
//        String line = "";
//        String cvsSplitBy = ","; // CSV文件的分隔符
//
//        try (Reader reader = new FileReader(csvFile);
//             CSVParser parser = new CSVParser(reader, CSVFormat.DEFAULT.withFirstRecordAsHeader()))  {
//            DateTimeFormatter timeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss");
//            for (CSVRecord record : parser) {
//                LocalTime time = LocalTime.parse(record.get(0), timeFormatter);
//                int timeInSeconds = time.toSecondOfDay();
//                if (timeInSeconds < startTime) {
//                    continue; // Skip rows before the start time
//                }
//                if (timeInSeconds > endTime) {
//                    break; // Stop processing if past the end time
//                }
//                String from = record.get(record.size() - 2);
//                String to = record.get(record.size() - 1);
//                BusTravelPlan tempTravelPlan = SimUtil.getBusTravelPlans(from, to);
//                if (tempTravelPlan == null) {
//                    continue;
//                }
//                passenger = new Passenger(busIdCounter, from, to, tempTravelPlan);
//                passenger.setEnterMTRTime(timeInSeconds);
//                result.add(passenger);
//            }
//
//        } catch (IOException e) {
//            LOGGER.error("Error reading CSV file", e);
//        }
//        return result;
//    }
    public static List<Passenger> BusPassenger(int startTime, int endTime) {
        List<Passenger> result = new ArrayList<>();
        String jsonFile = config.getProperty("file.bus.busPassengerInput");  // Update the file path
        long codeStartTime = 0;
        long codeEndTime = 0;


        // Loop from startTime to endTime
        for (int timeInSeconds = startTime; timeInSeconds < endTime; timeInSeconds++) {
            if (jsonData.has(String.valueOf(timeInSeconds))) {
                if (Objects.equals(config.getProperty("development.debug_mode"), "true")) {
                    codeStartTime = System.nanoTime();
                }
                JSONArray passengersArray = jsonData.getJSONArray(String.valueOf(timeInSeconds));
                if (Objects.equals(config.getProperty("development.debug_mode"), "true")) {
                    codeEndTime = System.nanoTime();
                    jsonReadTime += codeEndTime - codeStartTime;
                }
                for (int i = 0; i < passengersArray.length(); i++) {
                    JSONArray fromTo = passengersArray.getJSONArray(i);
                    String from = fromTo.getString(0);
                    String to = fromTo.getString(1);
                    if (Objects.equals(config.getProperty("development.debug_mode"), "true")) {
                        codeStartTime = System.nanoTime();
                    }
                    BusTravelPlan tempTravelPlan = SimUtil.getBusTravelPlans(from, to);
                    if (Objects.equals(config.getProperty("development.debug_mode"), "true")) {
                        codeEndTime = System.nanoTime();
                        databaseReadTime += codeEndTime - codeStartTime;
                    }
                    if (tempTravelPlan == null) {
                        continue;
                    }
                    Passenger passenger =
                            new Passenger(SmartSimLauncher.passengerCount.getAndIncrement(), from, to, tempTravelPlan);
                    passenger.setEnterBusTime(timeInSeconds);
                    result.add(passenger);
                    busIdCounter++;
                }
            }
        }
        return result;
    }

    public static List<Passenger> BusPassengerBatch(int startTime, int endTime) {
        List<Future<List<Passenger>>> futures = new ArrayList<>();
        List<Passenger> result = new ArrayList<>();
        AtomicLong codeStartTime = new AtomicLong();
        AtomicLong codeEndTime = new AtomicLong();
        AtomicLong rawThisBatch = new AtomicLong();
        AtomicLong routedThisBatch = new AtomicLong();
        AtomicLong missingThisBatch = new AtomicLong();
        AtomicLong failedTasksThisBatch = new AtomicLong();

        // Loop from startTime to endTime
        for (int timeInSeconds = startTime; timeInSeconds < endTime; timeInSeconds++) {
            if (jsonData.has(String.valueOf(timeInSeconds))) {
                int timeInSecondsFinal = timeInSeconds; // for lambda expression

                if (Objects.equals(config.getProperty("development.debug_mode"), "true")) {
                    codeStartTime.set(System.nanoTime());
                }
                JSONArray passengersArray = jsonData.getJSONArray(String.valueOf(timeInSeconds));
                rawThisBatch.addAndGet(passengersArray.length());
                if (Objects.equals(config.getProperty("development.debug_mode"), "true")) {
                    codeEndTime.set(System.nanoTime());
                    jsonReadTime += codeEndTime.get() - codeStartTime.get();
                }

                Callable<List<Passenger>> task = () -> {
                    List<String> fromToKeys = new ArrayList<>();
                    for (int i = 0; i < passengersArray.length(); i++) {
                        JSONArray fromTo = passengersArray.getJSONArray(i);
                        String from = fromTo.getString(0);
                        String to = fromTo.getString(1);
                        fromToKeys.add(from + "-->" + to);
                    }

                    // filter out repeating keys to reduce disk I/O unnecessary page load
                    List<String> uniqueFromToKeys = fromToKeys.stream().distinct().collect(Collectors.toList());
                    if (Objects.equals(config.getProperty("development.debug_mode"), "true")) {
                        codeStartTime.set(System.nanoTime());
                    }
                    Map<String, BusTravelPlan> travelPlanMap = getBusTravelPlansBatch(uniqueFromToKeys);
                    if (Objects.equals(config.getProperty("development.debug_mode"), "true")) {
                        codeEndTime.set(System.nanoTime());
                        databaseReadTime += codeEndTime.get() - codeStartTime.get();
                    }
                    List<Passenger> passengers = new ArrayList<>();
                    for (int i = 0; i < passengersArray.length(); i++) {
                        JSONArray fromTo = passengersArray.getJSONArray(i);
                        String from = fromTo.getString(0);
                        String to = fromTo.getString(1);
                        String fromToKey = from + "-->" + to;

                        BusTravelPlan tempTravelPlan = travelPlanMap.get(fromToKey);
                        if (tempTravelPlan != null) {
                            Passenger passenger =
                                    new Passenger(SmartSimLauncher.passengerCount.getAndIncrement(), from, to, tempTravelPlan);
                            passenger.setEnterBusTime(timeInSecondsFinal);
                            passengers.add(passenger);
                            busIdCounter++;
                            routedThisBatch.incrementAndGet();
                        } else {
                            missingThisBatch.incrementAndGet();
                        }
                    }
                    return passengers;
                };
                futures.add(databaseExecutor.submit(task));
            }
        }
        for (Future<List<Passenger>> future : futures) {
            try {
                result.addAll(future.get());
            } catch (InterruptedException e) {
                failedTasksThisBatch.incrementAndGet();
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while generating bus passengers", e);
            } catch (ExecutionException e) {
                failedTasksThisBatch.incrementAndGet();
                LOGGER.error("Error while copying bus travel plans from multithreading: {}", e);
            }
        }
        busDemandRawRecords.addAndGet(rawThisBatch.get());
        busDemandRoutedRecords.addAndGet(routedThisBatch.get());
        busDemandMissingPlans.addAndGet(missingThisBatch.get());
        busDemandFailedTasks.addAndGet(failedTasksThisBatch.get());

        // Missing OD plans are tolerated: those passengers are omitted from this
        // batch while the counters remain available for the end-of-run audit.
        // A sparse route-plan database must not terminate the whole simulation.
        return result;
    }


    /**
     * @param vehicles
     * @param busNetwork
     * @param privateCars
     * @param current_time
     */
    public static void speedUpdate(List<Car> vehicles, BusNetwork busNetwork, List<PrivateCar> privateCars
            , int current_time, NetworkV2 networkV2) {
        Map<String, Integer> linkWithRunningVehicleNumber = new HashMap<>();
        Map<String, List<Vehicle>> linkWithRunningVehicle = new HashMap<>();
        // Restore uncongested links before applying this interval's occupancy.
        networkV2.getLinkFreeSpeedMap().forEach((linkId, freeSpeed) -> {
            Link link = networkV2.network.getLinks().get(Id.createLinkId(linkId));
            if (link != null) {
                link.setFreespeed(freeSpeed);
            }
        });
        // achieve all links with car running
        analyzeTaxiInLinks(linkWithRunningVehicleNumber, linkWithRunningVehicle, vehicles);
        // achieve all links with bus running
        analyzeBusInLinks(linkWithRunningVehicleNumber, linkWithRunningVehicle, busNetwork.getRunningBuses(), 2);
        // achieve all links with private car running
        analyzePrivateCarInLinks(linkWithRunningVehicleNumber, linkWithRunningVehicle, privateCars);

//        Map<String, List<String>> linkWithTransactionNum = achieveLinkWithTransNum_TrafficFlow(busNetwork, current_time);
//
//        if (config.getProperty("log.mode").equals("true")) {
//            Simulator.saveAsCSV(linkWithTransactionNum, "CoreModule/src/main/resources/traffic_flow_09_17.csv", "trafficflow");
//        }

        // TODO: 2024/2/23 速度更新公式,最低速度为道路freeSpeed/2
        for (Map.Entry<String, Integer> link : linkWithRunningVehicleNumber.entrySet()) {
            Link networkLink = networkV2.network.getLinks().get(Id.createLinkId(link.getKey()));
            double freeSpeed = networkV2.getLinkFreeSpeedMap().getOrDefault(link.getKey(), DEFAULT_SPEED);

            double updateSpeed;
            if (config.getProperty("simulation.useBPRSpeedCalculation").equals("on")) {
                // Use BPR function for speed calculation
                List<Vehicle> vehiclesOnLink = linkWithRunningVehicle.get(link.getKey());
                updateSpeed = speedCalBPR(networkLink.getLength(), vehiclesOnLink, networkLink, freeSpeed);
            } else {
                // Use original simple speed calculation
                updateSpeed = speedCal(CAR_LENGTH, link.getValue(), networkLink.getLength(), freeSpeed);
            }

            // 对每一辆车更新速度，道路自己的freeSpeed也要更新，用来计算后续的最短时间
            linkWithRunningVehicle.get(link.getKey()).forEach(vehicle -> {
                vehicle.setSpeed(updateSpeed);
                networkLink.setFreespeed(updateSpeed);
            });
        }

        // TODO: this code is modified to record the taxi trafficflow composition only
        // // road vehicle count and composition of taxi mode only
//        Map<String, List<String>> linkWithTransactionNum_TrafficFlow = Simulator.achieveLinkWithTransNum_TrafficFlow_Taxi(current_time);
//        Simulator.saveAsCSV(linkWithTransactionNum_TrafficFlow, "CoreModule/src/main/resources/traffic_flow_taxi.csv", "taxi trafficflow composition");

        // // Deprecated: road vehicle composition of all vehicles
//        Map<String, List<String>> linkWithTransactionNum_TrafficFlow = Simulator.achieveLinkWithTransNum_TrafficFlow(busNetwork, current_time);
//        Simulator.saveAsCSV(linkWithTransactionNum_TrafficFlow, "src/main/resources/traffic_flow.csv", "trafficflow");

        // all road vehicle statistics (including taxi status composition) for emission estimation

        // 记录道路流量
//        Map<String, List<String>> linkWithTransactionNumRes = achieveLinkWithTransNum(busNetwork, current_time);
//        LOGGER.error(current_time + "\t" + org.jfree.data.json.impl.JSONObject.toJSONString(linkWithTransactionNumRes));
    }

    /**
     * function ：calculate car speed by running car number
     *
     * @param carLength  car length
     * @param carNum     car number
     * @param linkLength link length
     * @param freeSpeed  free speed
     * @return double
     */
    public static double speedCal(double carLength, int carNum, double linkLength, double freeSpeed) {
        return Math.max(freeSpeed * (1 - carNum / linkLength * carLength), 1);
    }

    /**
     * function: calculate car speed using BPR (Bureau of Public Roads) function
     * BPR function: t = t0 * (1 + α * (V/C)^β)
     * where: t = travel time, t0 = free flow travel time, V = volume, C = capacity
     * speed = distance / time, so speed = freeSpeed / (1 + α * (V/C)^β)
     *
     * @param linkLength link length in meters
     * @param vehicleList list of vehicles on this link
     * @param networkLink the matsim Link object to get capacity
     * @param freeSpeed free flow speed
     * @return calculated speed using BPR function
     */
    public static double speedCalBPR(double linkLength, List<Vehicle> vehicleList, Link networkLink, double freeSpeed) {
        if (vehicleList == null || vehicleList.isEmpty()) {
            return freeSpeed;
        }

        // Calculate average speed of vehicles on this link
        double averageVehicleSpeed = vehicleList.stream()
                .mapToDouble(Vehicle::getSpeed)
                .average()
                .orElse(freeSpeed);

        // Estimate traffic flow V = (average speed * number of vehicles) / link length
        // This gives us vehicles per unit length per unit time
        double trafficFlow = (averageVehicleSpeed * vehicleList.size()) / linkLength;

        // Get road capacity from the network link
        double capacity = networkLink.getCapacity();

        // Calculate volume to capacity ratio
        double volumeCapacityRatio = trafficFlow / capacity;

        // Apply BPR function: speed = freeSpeed / (1 + α * (V/C)^β)
        double bprFactor = 1 + BPR_ALPHA * Math.pow(volumeCapacityRatio, BPR_BETA);
        double calculatedSpeed = freeSpeed / bprFactor;

        // Ensure minimum speed of 1 m/s
        return Math.max(calculatedSpeed, 1);
    }

    public static void extractSingleLinkVehicleInfo(Map<String, Integer> linkWithRunningVehicleNumber,
                                                    Map<String, List<Vehicle>> linkWithRunningVehicle,
                                                    Vehicle vehicle, Link link, Integer vehicleWeight) {

        if (!linkWithRunningVehicleNumber.containsKey(link.getId().toString())) { // link was not added to map
            linkWithRunningVehicleNumber.put(link.getId().toString(), vehicleWeight);
            List<Vehicle> linkWithRunningCarList = new ArrayList<>();
            linkWithRunningCarList.add(vehicle);
            linkWithRunningVehicle.put(link.getId().toString(), linkWithRunningCarList);
        } else { // link was added to map
            linkWithRunningVehicleNumber.put(link.getId().toString(),
                    linkWithRunningVehicleNumber.get(link.getId().toString()) + vehicleWeight);
            List<Vehicle> linkWithRunningCarList = linkWithRunningVehicle.get(link.getId().toString());
            linkWithRunningCarList.add(vehicle);
            linkWithRunningVehicle.put(link.getId().toString(), linkWithRunningCarList);
        }
    }

    public static void analyzeTaxiInLinks(Map<String, Integer> linkWithRunningVehicleNumber,
                                          Map<String, List<Vehicle>> linkWithRunningVehicle, List<Car> vehicles) {
        vehicles.forEach(car -> {
            if (car.getCurrentLink() != null
                    && (car.getVehicleStatus() == VehicleStatus.CRUISING
                    || car.getVehicleStatus() == VehicleStatus.PICKUP
                    || car.getVehicleStatus() == VehicleStatus.DELIVERY)) {
                extractSingleLinkVehicleInfo(linkWithRunningVehicleNumber, linkWithRunningVehicle,
                        car, car.getCurrentLink(), 1);
            }
        });
    }

    /**
     * analyse taxi in links
     *
     * @param linkWithRunningVehicleNumber link with running bus number
     * @param linkWithRunningVehicle       link with running bus
     * @param vehicles                     all running vehicles
     * @param linkWithCoordinate
     */
    public static void analyzeTaxiInLinks(Map<String, Integer> linkWithRunningVehicleNumber,
                                          Map<String, List<Vehicle>> linkWithRunningVehicle, List<Car> vehicles,
                                          Map<String, Coord> linkWithCoordinate) {
        vehicles.forEach(car -> {
            if (car.getCurrentLink() != null
                    && (car.getVehicleStatus() == VehicleStatus.CRUISING
                    || car.getVehicleStatus() == VehicleStatus.PICKUP
                    || car.getVehicleStatus() == VehicleStatus.DELIVERY)) {
                Link link = car.getCurrentLink();
                extractSingleLinkVehicleInfo(linkWithRunningVehicleNumber, linkWithRunningVehicle, car, link, 1);
                // also, add the corresponding coordinate to the link id
                if (!linkWithCoordinate.containsKey(link.getId().toString())) {
                    linkWithCoordinate.put(link.getId().toString(), link.getCoord());
                }
            }
        });
    }

    public static void analyzePrivateCarInLinks(Map<String, Integer> linkWithRunningVehicleNumber,
                                                Map<String, List<Vehicle>> linkWithRunningVehicle, List<PrivateCar> vehicles) {
        vehicles.forEach(car -> {
            if (car.getCurrentLink() != null && car.getVehicleStatus() == VehicleStatus.DELIVERY) {
                extractSingleLinkVehicleInfo(linkWithRunningVehicleNumber, linkWithRunningVehicle,
                        car, car.getCurrentLink(), 1);
            }
        });
    }

    /**
     * analyse bus in links
     *
     * @param linkWithRunningVehicleNumber link with running bus number
     * @param linkWithRunningVehicle       link with running bus
     * @param runningBuses                 running bus info
     */
    public static void analyzeBusInLinks(Map<String, Integer> linkWithRunningVehicleNumber,
                                         Map<String, List<Vehicle>> linkWithRunningVehicle, Map<String, ArrayDeque<Bus>> runningBuses, int busWeight) {
        runningBuses.forEach((routeId, buses) -> {
            buses.forEach(bus -> {
                if (bus.getCurrentLink() != null && bus.getStatus() == PublicVehicleStatus.RUNNING) {
                    // Bus routing has exceptions "shortTrip", which will be activated when there does not exist the
                    // shortest path in database
                    // and node plan can not be generated. Thus, we directly check if bus currentNode is not null furst
                    extractSingleLinkVehicleInfo(linkWithRunningVehicleNumber, linkWithRunningVehicle,
                            bus, bus.getCurrentLink(), busWeight);
                }
            });
        });
    }

    public static void writeVehicleInfoToCsv(List<List<String>> vehicleInfos) throws IOException {
        String outPath = config.getProperty("file.vehicleInfo");
        File file = new File(outPath);
        boolean fileExists = file.exists();
        try (FileWriter out = new FileWriter(outPath, true)) {
            if (!fileExists) {
                out.append("id,time,status,pos,passengerId,type\n");
            }
            vehicleInfos.forEach(vehicleInfo -> {
                try {
                    out.append(String.join(",", vehicleInfo)).append("\n");
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public static void vehicleStatusSaveAsCSV(Map<String, Map<Integer, List<String>>> data,
                                              String filePath, String mode) {
        // 检查文件是否已存在
        File file = new File(filePath);
        boolean fileExists = file.exists();

        try (FileWriter writer = new FileWriter(file, true)) { // true 表示追加到文件末尾
            // 如果文件不存在，则添加列名

            if (mode.equals("default")) {
                if (!fileExists) {
                    writer.append("vehicle_type,time,vehicle_id,lng,lat,node_id,link_id,status,free_speed\n");
                }
                for (Map.Entry<String, Map<Integer, List<String>>> collection: data.entrySet()) {
                    collection.getValue().forEach((id, values) -> {
                        try {
                            writer.append(collection.getKey()).append(","); // vehicle type (taxi, private car)
                            writer.append(String.valueOf(values.get(0))).append(","); // current time
                            writer.append(String.valueOf(values.get(1))).append(","); // vehicle's id
                            writer.append(String.valueOf(values.get(2))).append(","); // current longitude
                            writer.append(String.valueOf(values.get(3))).append(","); // current latitude
                            writer.append(String.valueOf(values.get(4))).append(","); // current node's id
                            writer.append(String.valueOf(values.get(5))).append(","); // current link's id
                            writer.append(String.valueOf(values.get(6))).append(","); // current vehicle status
                            writer.append(String.valueOf(values.get(7))).append("\n"); // free speed

                        } catch (IOException e) {
                            LOGGER.error("Error while writing line to CSV writer: {}", e.getMessage());
                        }
                    });
                }
            }
            writer.flush();
        } catch (IOException e) {
            System.err.println("Error while writing to CSV: " + e.getMessage());
        }
    }

    public static void saveAsCSV(Map<String, List<String>> data, String filePath, String mode) {
        // 检查文件是否已存在
        File file = new File(filePath);
        boolean fileExists = file.exists();

        try (FileWriter writer = new FileWriter(file, true)) { // true 表示追加到文件末尾
            // 如果文件不存在，则添加列名

            if (mode.equals("trafficflow")) {
                if (!fileExists) {
                    writer.append("link_id,time,taxi,bus,pv,real_speed,free_speed\n");
                }

                // 遍历map并写入数据
                data.forEach((linkId, values) -> {
                    try {
                        writer.append(linkId).append(",");
                        writer.append(String.valueOf(values.get(0))).append(","); // time
                        writer.append(String.valueOf(values.get(1))).append(","); // taxi
                        writer.append(String.valueOf(values.get(2))).append(","); // bus
                        writer.append(String.valueOf(values.get(3))).append(","); // pv
                        writer.append(String.valueOf(values.get(4))).append(","); // real_speed
                        writer.append(String.valueOf(values.get(5))).append("\n"); // free_speed
                    } catch (IOException e) {
                        System.err.println("Error while writing to CSV: " + e.getMessage());
                    }
                });
            } else if (mode.equals("taxi trafficflow composition")) { // recording taxi status composition only
                if (!fileExists) {
                    writer.append("link_id,time,Lng,Lat,DELIVERY,PICKUP,CRUISING,EMPTY\n");
                }

                // 遍历map并写入数据
                data.forEach((linkId, values) -> {
                    try {
                        writer.append(linkId).append(",");
                        writer.append(String.valueOf(values.get(0))).append(","); // time
                        writer.append(String.valueOf(values.get(1))).append(","); // coord X
                        writer.append(String.valueOf(values.get(2))).append(","); // coord Y
                        writer.append(String.valueOf(values.get(3))).append(","); // DELIVERY
                        writer.append(String.valueOf(values.get(4))).append(","); // PICKUP
                        writer.append(String.valueOf(values.get(5))).append(","); // CRUISING
                        writer.append(String.valueOf(values.get(6))).append("\n"); // EMPTY
                    } catch (IOException e) {
                        System.err.println("Error while writing to CSV: " + e.getMessage());
                    }
                });
            } else if (mode.equals("emission")) {
                if (!fileExists) {
                    writer.append("link_id,time,Lng,Lat,from_Lng,from_Lat,to_Lng,to_Lat," +
                            "DELIVERY,PICKUP,CRUISING,EMPTY,taxi,private,bus,free_speed,link_speed\n");
                }
                // 遍历map并写入数据
                data.forEach((linkId, values) -> {
                    try {
                        writer.append(linkId).append(",");
                        writer.append(String.valueOf(values.get(0))).append(","); // time
                        writer.append(String.valueOf(values.get(1))).append(","); // lng
                        writer.append(String.valueOf(values.get(2))).append(","); // lat
                        writer.append(String.valueOf(values.get(3))).append(","); // from lng
                        writer.append(String.valueOf(values.get(4))).append(","); // from lat
                        writer.append(String.valueOf(values.get(5))).append(","); // to lng
                        writer.append(String.valueOf(values.get(6))).append(","); // to lat
                        writer.append(String.valueOf(values.get(7))).append(","); // DELIVERY
                        writer.append(String.valueOf(values.get(8))).append(","); // PICKUP
                        writer.append(String.valueOf(values.get(9))).append(","); // CRUISING
                        writer.append(String.valueOf(values.get(10))).append(","); // EMPTY
                        writer.append(String.valueOf(values.get(11))).append(","); // taxi
                        writer.append(String.valueOf(values.get(12))).append(","); // private
                        writer.append(String.valueOf(values.get(13))).append(","); // bus
                        writer.append(String.valueOf(values.get(14))).append(","); // free speed
                        writer.append(String.valueOf(values.get(15))).append("\n"); // real-time link speed
                    } catch (IOException e) {
                        System.err.println("Error while writing to CSV: " + e.getMessage());
                    }
                });
            }

            writer.flush();
        } catch (IOException e) {
            System.err.println("Error while writing to CSV: " + e.getMessage());
        }
    }

    public static void logTrainStatus(int currentTime, Map<LineCode, Map<StationCode, ArrayDeque<MTRTrain>>> runningTrains) {
        String filename = System.getProperty("user.dir")
                + File.separator
                + config.getProperty("log.MTR.trainLog.directory")
                + currentIteration + "-"
                + config.getProperty("log.MTR.trainLog.filename");
        File file = new File(filename);
        boolean fileExists = file.exists();

        try (FileWriter writer = new FileWriter(file, true)) {
            // Write CSV header if the file is empty
            if (!fileExists) {
                writer.append("Timestamp,Train ID,Line Code,Current Status,Current Station,Next Station,Time to Next Station,Time to Departure\n");
            }

            for (Map.Entry<LineCode, Map<StationCode, ArrayDeque<MTRTrain>>> lineEntry : runningTrains.entrySet()) {
                LineCode lineCode = lineEntry.getKey();
                Map<StationCode, ArrayDeque<MTRTrain>> stationMap = lineEntry.getValue();

                for (Map.Entry<StationCode, ArrayDeque<MTRTrain>> stationEntry : stationMap.entrySet()) {
                    ArrayDeque<MTRTrain> trains = stationEntry.getValue();

                    for (MTRTrain train : trains) {
                        String logEntry = String.format("%s,%s,%s,%s,%s,%s,%s,%s\n",
                                currentTime,
                                train.getId(),
                                lineCode,
                                train.getStatus(),
                                train.getCurrentStation(),
                                train.getNextStation(),
                                train.getETA(),
                                train.getRemainingBoardingTime());

                        writer.append(logEntry);
                    }
                }
            }
            writer.flush();
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public static void printStepTimeCost(List<Integer> hourMatch, long busGeneratePassengerTime,
                                   long railGeneratePassengerTime, long publicTransitTotalTime, long cruisingTime,
                                   long taxiRoutingTime, long matchingTime, long privateModuleTime,
                                   long statusUpdateTime, int currentSimulationProgress) {
        System.out.print("\rProgress: " + currentSimulationProgress + "%");
        System.out.println(hourMatch);
        System.out.println("Timing Results (in milliseconds):");
        System.out.println("Bus Generate Passenger Time: " + busGeneratePassengerTime / 1e9 + " s");
        System.out.println("Rail Generate Passenger Time: " + railGeneratePassengerTime / 1e9 + " s");
        System.out.println("Public Transit Total Time: " + publicTransitTotalTime / 1e9 + " s");
        System.out.println("Bus Read Json File Time: " + SimUtil.jsonReadTime / 1e9 + " s");
        System.out.println("Bus Read Json File Time: " + SimUtil.jsonReadTime / 1e9 + " s");
        System.out.println("Bus Lookup Database Time: " + SimUtil.databaseReadTime / 1e9 + " s");
        System.out.println("Cruising Time: " + cruisingTime / 1e9 + " s");
        System.out.println("Matching Time: " + matchingTime / 1e9 + " s");
        System.out.println("Taxi Routing Time: " + taxiRoutingTime / 1e9 + " s");
        System.out.println("Private Module Time: " + privateModuleTime / 1e9 + " s");
        System.out.println("Status Update Time: " + statusUpdateTime / 1e9 + " s");
        System.out.println(now());
    }

    public static void printTotalTimeCost(List<Integer> hourMatch, long busGeneratePassengerTime,
                                    long railGeneratePassengerTime, long publicTransitTotalTime, long cruisingTime,
                                    long taxiRoutingTime, long matchingTime, long statusUpdateTime, long loopStartTime,
                                    long loopEndTime) {
        // print taxi match rate hourly
        System.out.println(hourMatch);
        System.out.println("Timing Results (in milliseconds):");
        System.out.println("Bus Generate Passenger Time: " + busGeneratePassengerTime / 1e9 + " s");
        System.out.println("Rail Generate Passenger Time: " + railGeneratePassengerTime / 1e9 + " s");
        System.out.println("Public Transit Total Time: " + publicTransitTotalTime / 1e9 + " s");
        System.out.println("Bus Read Json File Time: " + SimUtil.jsonReadTime / 1e9 + " s");
        System.out.println("Bus Read Json File Time: " + SimUtil.jsonReadTime / 1e9 + " s");
        System.out.println("Bus Lookup Database Time: " + SimUtil.databaseReadTime / 1e9 + " s");
        System.out.println("Cruising Time: " + cruisingTime / 1e9 + " s");
        System.out.println("Routing Time: " + taxiRoutingTime / 1e9 + " s");
        System.out.println("Matching Time: " + matchingTime / 1e9 + " s");
        System.out.println("Status Update Time: " + statusUpdateTime / 1e9 + " s");
        System.out.println("Simulation Total Time: " + (loopEndTime - loopStartTime) / 1e9 + " s");
        System.out.println("private not running count : " + PrivateCarService.PRIVATE_COUNT);
        System.out.println("private running count : " + Simulator.privateCount);
    }

    public static void printGlobalStatistics(int finishedBusPassengerCount,
                                             int finishedMTRPassengerCount, long totalBusWaitingTime,
                                             long totalBusOnBoardTime, long totalMTRWaitingTime,
                                             long totalMTROnBoardTime, Simulator simulator,
                                             PricingService pricingService) throws IOException {
        String filePath = System.getProperty("user.dir")
                + File.separator
                + config.getProperty("log.globalStatistics.directory")
                + File.separator
                + config.getProperty("log.globalStatistics.text.filename");
        try (PrintWriter writer = new PrintWriter(new FileWriter(filePath))) {
            if (config.getProperty("simulation.multimodal.transit").equals("on")) {
                // Write all statistics to the file instead of System.out
                writer.println("\n=== TRANSIT PASSENGER TIME STATISTICS ===");

                writer.println("\nBUS STATISTICS:");
                writer.println("Total completed passengers: " + finishedBusPassengerCount);
                writer.println("Total waiting time: " + totalBusWaitingTime + " time units");
                writer.println("Total on-board time: " + totalBusOnBoardTime + " time units");
                double avgBusWaitingTime = finishedBusPassengerCount > 0 ? (double) totalBusWaitingTime / finishedBusPassengerCount : 0;
                double avgBusOnBoardTime = finishedBusPassengerCount > 0 ? (double) totalBusOnBoardTime / finishedBusPassengerCount : 0;
                writer.println("Average waiting time per passenger: " + String.format("%.2f", avgBusWaitingTime) + " time units");
                writer.println("Average on-board time per passenger: " + String.format("%.2f", avgBusOnBoardTime) + " time units");

                writer.println("\nMTR STATISTICS:");
                writer.println("Total completed passengers: " + finishedMTRPassengerCount);
                writer.println("Total waiting time: " + totalMTRWaitingTime + " time units");
                writer.println("Total on-board time: " + totalMTROnBoardTime + " time units");
                double avgMTRWaitingTime = finishedMTRPassengerCount > 0 ? (double) totalMTRWaitingTime / finishedMTRPassengerCount : 0;
                double avgMTROnBoardTime = finishedMTRPassengerCount > 0 ? (double) totalMTROnBoardTime / finishedMTRPassengerCount : 0;
                writer.println("Average waiting time per passenger: " + String.format("%.2f", avgMTRWaitingTime) + " time units");
                writer.println("Average on-board time per passenger: " + String.format("%.2f", avgMTROnBoardTime) + " time units");

            }
            writer.println("\nTAXI STATISTICS:");
            TaxiKpiRecorder.TaxiKpiSummary taxi = getTaxiKpiSummary();
            writer.println("Arrived taxi requests: " + taxi.getArrivals());
            writer.println("Successfully matched requests: " + taxi.getMatched());
            writer.println("Timed-out requests: " + taxi.getTimedOut());
            writer.println("Pending requests at simulation end: " + taxi.getPending());
            writer.println("Request accounting difference: " + taxi.getAccountingDifference());
            writer.println("Matching share of arrivals: " + taxi.getMatchingShareOfArrivals());
            writer.println("Resolved-request match rate: " + taxi.getResolvedMatchRate());
            writer.println("Matched request-to-match wait mean (seconds): "
                    + taxi.getMatchedRequestToMatchWaitMeanSeconds());
            writer.println("Matched request-to-match wait P50 (seconds): "
                    + taxi.getMatchedRequestToMatchWaitP50Seconds());
            writer.println("Matched request-to-match wait P90 (seconds): "
                    + taxi.getMatchedRequestToMatchWaitP90Seconds());
            writer.println("Picked-up requests: " + taxi.getPickedUp());
            writer.println("Matched but not yet picked up: " + taxi.getMatchedNotYetPickedUp());
            writer.println("Picked-up request-to-pickup wait mean (seconds): "
                    + taxi.getPickedUpRequestToPickupWaitMeanSeconds());
            writer.println("Picked-up request-to-pickup wait P50 (seconds): "
                    + taxi.getPickedUpRequestToPickupWaitP50Seconds());
            writer.println("Picked-up request-to-pickup wait P90 (seconds): "
                    + taxi.getPickedUpRequestToPickupWaitP90Seconds());
            writer.println("Delivery vehicle-seconds: " + taxi.getDeliveryVehicleSeconds());
            writer.println("Pickup vehicle-seconds: " + taxi.getPickupVehicleSeconds());
            writer.println("Cruising vehicle-seconds: " + taxi.getCruisingVehicleSeconds());
            writer.println("Empty vehicle-seconds: " + taxi.getEmptyVehicleSeconds());
            writer.println("Offline vehicle-seconds: " + taxi.getOfflineVehicleSeconds());
            writer.println("Occupied online utilization (delivery / online vehicle-seconds): "
                    + taxi.getOccupiedOnline());
            writer.println("Engaged online utilization ((pickup + delivery) / online vehicle-seconds): "
                    + taxi.getEngagedOnline());

            writer.println("\nOVERALL PRICING STATISTICS:");
            // Add Bus pricing statistics (only total revenue and average fare)
            if (config.getProperty("simulation.multimodal.transit").equals("on")) {
                double busTotalRevenue = pricingService.getTotalRevenueByMode(TransportationMode.BUS);
                double busAvgFare = pricingService.getAverageFareByMode(TransportationMode.BUS);
                writer.println("Bus total fare revenue: HK$" + String.format("%.2f", busTotalRevenue));
                writer.println("Average fare per passenger: HK$" + String.format("%.2f", busAvgFare));
                double metroTotalRevenue = pricingService.getTotalRevenueByMode(TransportationMode.METRO);
                double metroAvgFare = pricingService.getAverageFareByMode(TransportationMode.METRO);
                writer.println("MTR total fare revenue: HK$" + String.format("%.2f", metroTotalRevenue));
                writer.println("Average fare per passenger: HK$" + String.format("%.2f", metroAvgFare));
            }
            double taxiTotalRevenue = pricingService.getTotalRevenueByMode(TransportationMode.TAXI);
            double taxiAvgFare = pricingService.getAverageFareByMode(TransportationMode.TAXI);
            writer.println("Taxi total fare revenue: HK$" + String.format("%.2f", taxiTotalRevenue));
            writer.println("Average fare per passenger: HK$" + String.format("%.2f", taxiAvgFare));
        }
    }

    public static void main(String[] args) {
        System.out.println(getDistance(114.16336910000001, 22.332303500000002, 114.16054430000001, 22.3321659));
        System.out.println(getSide(22.5379654, 114.0993126));
    }

}
