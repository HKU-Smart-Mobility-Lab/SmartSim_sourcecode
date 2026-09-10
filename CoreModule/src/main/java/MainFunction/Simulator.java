package MainFunction;

import DataModule.Input.DemandInput;
import DataModule.Input.SupplyInput;
import EntityModule.Demand.Passenger;
import EntityModule.Facilities.BusNetwork;
import EntityModule.Transportation.*;
import OSMModule.NetworkV2;
import PricingModule.PricingService;
import RoutingModule.MatchingValue;
import RoutingModule.Travel;
import RoutingModule.TravelPlan;
import ServiceModule.ITransStatusUpdate;
import ServiceModule.PrivateCarService;
import ServiceModule.TaxiCarService;
import Utils.SimUtil;
import Utils.VehicleMovement;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.router.speedy.SpeedyMultiSourceALT;
import org.springframework.util.CollectionUtils;
import router.DijkstraFactory;
import router.costcalculators.OnlyTimeDependentTravelDisutility;
import router.util.*;
import trafficmonitoring.FreeSpeedTravelTime;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;

import static Utils.SimUtil.analyzeBusInLinks;
import static Utils.SimUtil.analyzePrivateCarInLinks;

/**
 * 模拟器
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023 /4/22 17:14
 */
@Setter
@Getter
public class Simulator {

    private final Logger LOGGER = LogManager.getLogger(Simulator.class);

    private final SupplyInput supplyInput = new SupplyInput();

    private final DemandInput demandInput = new DemandInput();

    public Map<Integer, List<Passenger>> taxiPassengers;

    public Map<Integer, List<Passenger>> privatePassengers;

    /** Legacy API retained for Main.java; full validation no longer duplicates all taxi coordinates here. */
    public Map<Integer, Map<Integer, List<Double>>> allPassengerPos = new HashMap<>();

    private List<Passenger> leftPassengers = new ArrayList<>();

    public List<Car> vehicles;

    // New private cars are collected by workers and merged after their latch;
    // movement/removal then happens on the simulation thread.
    public List<PrivateCar> privateCars = new ArrayList<>();

    public List<PrivateCar> preprocessedPrivateCars = new CopyOnWriteArrayList<>();

    private List<Passenger> currentPassengers;

    private Map<Integer, List<Passenger>> servingTaxiPassengersMap = new HashMap<>();

    private Properties config;

    private int totalSteps;

    public int currentTime;

    public NetworkV2 networkV2;

    public LeastCostPathCalculator router;

    public SpeedyMultiSourceALT multiSourceALT;

    private final Random RANDOM = new Random();

    private Map<Integer, List<Node>> gridToNode;

    private List<Integer> nonEmptyGridIds = Collections.emptyList();

    public Map<Integer, List<List<Double>>> carRoute = new HashMap<>();

    public Map<Integer, List<List<Integer>>> recordMatchRes = new HashMap<>();

    public Map<String, ITransStatusUpdate> SERVICE = new HashMap<>();

    private final List<VehicleStatus> RUNNING_CAR_STATUS = new ArrayList<>();

    private PricingService pricingService;

    /**
     * 默认速度：单位m/s
     */
    public static final double DEFAULT_SPEED = 15;

    private static final double DEFAULT_LINE_CAR_NUMBER = 20;

    public static int privateCount = 0;

    public static TravelTime travelTime = new FreeSpeedTravelTime();
    public static TravelDisutility travelDisutility = new OnlyTimeDependentTravelDisutility(travelTime);

    public static LeastCostPathCalculator routerNew;

    public static Map<Network, PreProcessLandmarks> preProcessData = new HashMap<>();
    public static Map<Network, PreProcessDijkstra> preProcessData2 = new HashMap<>();

    public static Map<Network, PreProcessEuclidean> preProcessEuclideanMap = new HashMap<>();


    /**
     * 仿真间隔
     */
    private int simulatorDelta;

    /**
     * 最大等待时间
     */
    private int maxWaitingTime;

    private TaxiCarService taxiCarService;

    private PrivateCarService privateCarService;

    private boolean isTaxiPassenger(Passenger passenger) {
        return passenger != null && !CollectionUtils.isEmpty(passenger.getTravelPlans())
                && !CollectionUtils.isEmpty(passenger.getTravelPlans().get(0).getTravelPlan())
                && passenger.getTravelPlans().get(0).getTravelPlan().get(0).equals(Travel.TAXI);
    }

    /**
     * Refresh request-to-current-time waits and remove expired taxi requests before
     * matching. This prevents an order at the timeout threshold from being matched
     * first and expired second.
     */
    public int expireWaitingTaxiPassengers() {
        int expired = 0;
        Iterator<Passenger> iterator = leftPassengers.iterator();
        while (iterator.hasNext()) {
            Passenger passenger = iterator.next();
            if (!isTaxiPassenger(passenger)) {
                continue;
            }
            int waitingTime = Math.max(0, currentTime - passenger.getStartTime());
            passenger.setWaitingTime(waitingTime);
            if (waitingTime >= maxWaitingTime) {
                iterator.remove();
                totalTimeOutTaxiPassengerCount++;
                SimUtil.recordTaxiTimedOut(passenger, currentTime);
                expired++;
            }
        }
        return expired;
    }

    /** Update driver availability without interrupting an in-progress passenger trip. */
    public void updateTaxiShiftStatuses() {
        for (Car car : vehicles) {
            boolean onShift = currentTime >= car.getStartTime() && currentTime < car.getEndTime();
            if (onShift && car.getVehicleStatus() == VehicleStatus.OFFLINE) {
                car.setVehicleStatus(VehicleStatus.EMPTY);
            } else if (!onShift && (car.getVehicleStatus() == VehicleStatus.EMPTY
                    || car.getVehicleStatus() == VehicleStatus.CRUISING)) {
                car.setVehicleStatus(VehicleStatus.OFFLINE);
            }
        }
    }


    private Map<String, Integer> linkWithRunningCarNumber = new HashMap<>();

    private Map<String, List<Vehicle>> linkWithRunningCar = new HashMap<>();

    private ThreadPoolExecutor taxiThreadPoolExecutor;

    private ThreadPoolExecutor privateThreadPoolExecutor;

    private ThreadPoolExecutor cruisingThreadPoolExecutor;


    public Map<String, List<List<String>>> vehicleInfo = new HashMap<>();

    public Map<String, List<List<String>>> passengerInfo = new HashMap<>();

    private long totalTimeOutTaxiPassengerCount = 0;
    private long totalTraveledTaxiPassengerCount = 0;
    private long totalTaxiPassengerWaitingTime = 0;
    private long totalTaxiPassengerPickupTime = 0;
    private long totalTraveledTaxiPassengerTripTime = 0;

    static {

    }

    public Simulator(Properties props, PricingService pricingService) {
        RUNNING_CAR_STATUS.add(VehicleStatus.CRUISING);
        RUNNING_CAR_STATUS.add(VehicleStatus.PICKUP);
        RUNNING_CAR_STATUS.add(VehicleStatus.DELIVERY);
//        SERVICE.put("TAXI", new TaxiCarService());

        taxiCarService = new TaxiCarService(pricingService);
        privateCarService = new PrivateCarService();
        taxiThreadPoolExecutor = new ThreadPoolExecutor(10, 15, 100, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(18000), new ThreadPoolExecutor.CallerRunsPolicy());
        privateThreadPoolExecutor = new ThreadPoolExecutor(10, 15, 100, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(180000), new ThreadPoolExecutor.CallerRunsPolicy());
        // A full fleet can become cruise-eligible at the same instant. CallerRuns
        // supplies back-pressure instead of aborting the simulation when the
        // bounded queue fills.
        cruisingThreadPoolExecutor = new ThreadPoolExecutor(15, 15, 100, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(18000), new ThreadPoolExecutor.CallerRunsPolicy());
        this.pricingService = pricingService;
        config = props;
    }

    public Map<Integer, List<TravelPlan>> achieveNoMatchedPassengersTravelPlan() {

        return leftPassengers.stream().collect(Collectors.toMap(Passenger::getOrderId, Passenger::getTravelPlans));
    }

    public Map<Integer, Passenger> achieveNoMatchedPassengers() {
        return leftPassengers.stream().collect(Collectors.toMap(Passenger::getOrderId, Function.identity()));
    }

    public List<Car> achieveCruisingCar() {
        return vehicles.stream().filter(x -> x.getVehicleStatus() == VehicleStatus.CRUISING)
                .collect(Collectors.toList());
    }

    public List<Car> achieveNoMatchedCar() {
        return vehicles.stream()
                .filter(x -> x.getVehicleStatus() == VehicleStatus.CRUISING || x.getVehicleStatus() == VehicleStatus.EMPTY)
                .collect(Collectors.toList());
    }

    public Map<Integer, Car> achieveNoMatchedCarMap() {
        return vehicles.stream()
                .filter(x -> x.getVehicleStatus() == VehicleStatus.CRUISING || x.getVehicleStatus() == VehicleStatus.EMPTY)
                .collect(Collectors.toMap(Car::getId, Function.identity()));
    }

    public List<Car> achieveEmptyCar() {
        return vehicles.stream().filter(x -> x.getVehicleStatus() == VehicleStatus.EMPTY).collect(Collectors.toList());
    }

    public Map<Integer, Car> achieveCruisingCarMap() {
        // return vehicles.stream().filter(x->x.getVehicleStatus()== VehicleStatus.CRUISING).collect(Collectors.toList
        // ());
        return vehicles.stream().filter(x -> x.getVehicleStatus() == VehicleStatus.CRUISING)
                .collect(Collectors.toMap(Car::getId, Function.identity()));
    }

    public void loadNetwork() {
        networkV2 = new NetworkV2();
        networkV2.setSpeedCoefficient(Float.parseFloat(config.getProperty("simulation.carspeedCoefficient")));
        networkV2.read(System.getProperty("user.dir")
                + File.separator + String.valueOf(config.getProperty("file.roadnetwork")));
        TravelTime travelTime = new FreeSpeedTravelTime();
        TravelDisutility travelDisutility = new OnlyTimeDependentTravelDisutility(travelTime);
        // 读入格子对应的节点
        gridToNode = SimUtil.storeNodeWithGridInfo(networkV2.network.getNodes());
        nonEmptyGridIds = gridToNode.entrySet().stream()
                .filter(entry -> !entry.getValue().isEmpty())
                .map(Map.Entry::getKey)
                .collect(Collectors.toList());
    }

    public void addLinkLength() throws IOException {
        String root = System.getProperty("user.dir");
        String FileName = "statisticData.csv";
        String saveFileName = "statisticData2.csv";
        String path = root + File.separator + "CoreModule" + File.separator + "src" + File.separator + "main"
                + File.separator + "resources" + File.separator;
        String filePath = path + FileName;
        String outPath = path + saveFileName;
        Reader in = new FileReader(filePath);
        Writer out = new FileWriter(outPath);
        CSVParser parser = new CSVParser(in, CSVFormat.DEFAULT.withHeader());

        List<String> headers = new ArrayList<>(Arrays.asList("id", "Time", "carFlow", "linkSpeed", "Type"));
        headers.add("linkLength"); // 添加新的列名
        headers.add("wayId");
        CSVPrinter printer = new CSVPrinter(out, CSVFormat.EXCEL.withHeader(headers.toArray(new String[0])));

        for (CSVRecord record : parser.getRecords()) {
            List<String> values = new ArrayList<>(record.toMap().values());
            Link link = networkV2.network.getLinks().get(Id.createLinkId(values.get(0)));
            values.add(String.valueOf(link.getLength())); // 添加新列的值
            values.add(String.valueOf(link.getAttributes().getAttribute("origid"))); // 添加新列的值
            printer.printRecord(values);
        }

        printer.close();
        in.close();
        out.close();
    }

    /**
     * 交通流更新
     */
    private void trafficFlowUpdate() {
        // TODO: 2023/4/22 交通流量更新
    }

    /**
     * 速度更新
     */
    @Deprecated
    public void speedUpdate() {
        analyseTaxiInLinks();

        // TODO: 2024/2/23 速度更新公式,最低速度为道路freeSpeed/2
        for (Map.Entry<String, Integer> link : linkWithRunningCarNumber.entrySet()) {
            Link networdkLink = networkV2.network.getLinks().get(Id.createLinkId(link.getKey()));
            double updateSpeed =
                    networdkLink.getFreespeed() * (1 - Math.min(link.getValue() / DEFAULT_LINE_CAR_NUMBER, 0.5));
            // 对每一辆车更新速度，道路的freeSpeed不更新
            linkWithRunningCar.get(link.getKey()).forEach(car -> {
                car.setSpeed(updateSpeed);
            });
        }
    }

    private void analyseTaxiInLinks() {
        linkWithRunningCarNumber = new HashMap<>();
        linkWithRunningCar = new HashMap<>();
        vehicles.forEach(car -> {
            List<Link> links = new ArrayList<>(car.getCurrentNode().getOutLinks().values());
            links.forEach(link -> {
                SimUtil.extractSingleLinkVehicleInfo(linkWithRunningCarNumber, linkWithRunningCar, car, link, 1);
            });
        });
    }

    private void moveTaxiVehicles() {
        for (Car car : vehicles) {
            if (!RUNNING_CAR_STATUS.contains(car.getVehicleStatus())) {
                continue;
            }
            List<Link> pathLinks = car.getItineraryLinkList();
            List<Node> pathNodes = car.getItineraryNodeIdList();
            if (pathLinks == null || pathNodes == null || pathLinks.isEmpty()
                    || pathNodes.size() != pathLinks.size() + 1) {
                LOGGER.error("Taxi {} has an invalid active path; links={}, nodes={}", car.getId(),
                        pathLinks == null ? -1 : pathLinks.size(),
                        pathNodes == null ? -1 : pathNodes.size());
                car.setVehicleStatus(VehicleStatus.EMPTY);
                car.setTimeToNextNode(0.0);
                car.setCurrentLinkProgressed(false);
                continue;
            }

            double speed = car.getSpeed() > 0 ? car.getSpeed() : DEFAULT_SPEED;
            int startNextNodeIndex = car.getNextNodeIndex();
            double remaining = car.getTimeToNextNode();
            if (remaining <= 0.0 && startNextNodeIndex <= pathLinks.size()) {
                remaining = pathLinks.get(startNextNodeIndex - 1).getLength() / speed;
            }
            VehicleMovement.StepResult movement = VehicleMovement.advance(pathLinks,
                    startNextNodeIndex, remaining, speed, currentTime, simulatorDelta);
            SimUtil.recordLinkCrossings(movement, "taxi");
            recordTaxiPickupTransition(car, startNextNodeIndex, movement);

            car.setNextNodeIndex(movement.getNextNodeIndex());
            car.setTimeToNextNode(movement.getRemainingTimeToNextNodeSeconds());
            int reachedNodeIndex = Math.min(movement.getNextNodeIndex() - 1, pathNodes.size() - 1);
            Node reachedNode = pathNodes.get(reachedNodeIndex);
            car.setCurrentNode(reachedNode);
            car.setLng(reachedNode.getCoord().getX());
            car.setLat(reachedNode.getCoord().getY());
            car.setRegionId(SimUtil.getSide(car.getLat(), car.getLng()));

            if (movement.isComplete()) {
                VehicleStatus completedStatus = car.getStatusList().isEmpty()
                        ? car.getVehicleStatus()
                        : car.getStatusList().get(car.getStatusList().size() - 1);
                car.setCurrentLink(pathLinks.get(pathLinks.size() - 1));
                if (VehicleStatus.CRUISING.equals(completedStatus)) {
                    car.setCruisingTime(currentTime + simulatorDelta);
                }
                if (VehicleStatus.DELIVERY.equals(completedStatus)) {
                    car.setCurrentPassengerId(Integer.MIN_VALUE);
                }
                car.setVehicleStatus(VehicleStatus.EMPTY);
                car.setCurrentLinkProgressed(false);
            } else {
                int activeLinkIndex = movement.getNextNodeIndex() - 1;
                car.setCurrentLink(pathLinks.get(activeLinkIndex));
                car.setCurrentLinkProgressed(currentTaxiLinkProgressedAfterStep(
                        startNextNodeIndex, movement));
                if (activeLinkIndex < car.getStatusList().size()) {
                    car.setVehicleStatus(car.getStatusList().get(activeLinkIndex));
                }
            }
        }
    }

    private boolean currentTaxiLinkProgressedAfterStep(
            int startNextNodeIndex, VehicleMovement.StepResult movement) {
        if (movement.getNextNodeIndex() == startNextNodeIndex) {
            return simulatorDelta > 0;
        }
        List<VehicleMovement.Crossing> crossings = movement.getCrossings();
        if (crossings.isEmpty()) {
            return false;
        }
        double stepEnd = currentTime + simulatorDelta;
        double tolerance = Math.max(1.0e-9, simulatorDelta * 1.0e-9);
        double lastCrossingTime = crossings.get(crossings.size() - 1).getEventTimeSeconds();
        return lastCrossingTime < stepEnd - tolerance;
    }

    /**
     * A passenger boards when the taxi completes the final PICKUP link and
     * enters the first DELIVERY link (or finishes a route whose delivery path
     * has no links). VehicleMovement supplies the exact within-step crossing
     * time, so this remains correct when one step crosses several short links.
     */
    private void recordTaxiPickupTransition(Car car, int startNextNodeIndex,
                                            VehicleMovement.StepResult movement) {
        int orderId = car.getCurrentPassengerId();
        if (orderId == Integer.MIN_VALUE || car.getStatusList() == null) {
            return;
        }
        List<VehicleStatus> statuses = car.getStatusList();
        List<VehicleMovement.Crossing> crossings = movement.getCrossings();
        for (int crossingOffset = 0; crossingOffset < crossings.size(); crossingOffset++) {
            int completedLinkIndex = startNextNodeIndex - 1 + crossingOffset;
            int nextLinkIndex = completedLinkIndex + 1;
            if (completedLinkIndex < 0 || completedLinkIndex >= statuses.size()) {
                continue;
            }
            if (statuses.get(completedLinkIndex) == VehicleStatus.PICKUP
                    && (nextLinkIndex >= statuses.size()
                    || statuses.get(nextLinkIndex) == VehicleStatus.DELIVERY)) {
                SimUtil.recordTaxiPickedUp(orderId,
                        crossings.get(crossingOffset).getEventTimeSeconds());
            }
        }
    }

    private Car findTaxiVehicleById(int carId) {
        // Full-sample input keeps row IDs and list positions aligned. Preserve
        // correctness for sampled/shuffled lists with a short fallback scan.
        if (carId > 0 && carId <= vehicles.size()) {
            Car indexed = vehicles.get(carId - 1);
            if (indexed.getId() == carId) {
                return indexed;
            }
        }
        for (Car car : vehicles) {
            if (car.getId() == carId) {
                return car;
            }
        }
        return null;
    }

    private void movePrivateCars() {
        for (PrivateCar car : privateCars) {
            List<Link> pathLinks = car.getItineraryLinkList();
            List<Node> pathNodes = car.getItineraryNodeIdList();
            if (pathLinks == null || pathNodes == null || pathLinks.isEmpty()
                    || pathNodes.size() != pathLinks.size() + 1) {
                LOGGER.error("Private car {} has an invalid active path; links={}, nodes={}", car.getId(),
                        pathLinks == null ? -1 : pathLinks.size(),
                        pathNodes == null ? -1 : pathNodes.size());
                car.setVehicleStatus(VehicleStatus.EMPTY);
                continue;
            }

            double speed = car.getSpeed() > 0 ? car.getSpeed() : DEFAULT_SPEED;
            int startNextNodeIndex = car.getNextNodeIndex();
            double remaining = car.getTimeToNextNode();
            if (remaining <= 0.0 && startNextNodeIndex <= pathLinks.size()) {
                remaining = pathLinks.get(startNextNodeIndex - 1).getLength() / speed;
            }
            VehicleMovement.StepResult movement = VehicleMovement.advance(pathLinks,
                    startNextNodeIndex, remaining, speed, currentTime, simulatorDelta);
            SimUtil.recordLinkCrossings(movement, "private_car");

            car.setNextNodeIndex(movement.getNextNodeIndex());
            car.setTimeToNextNode(movement.getRemainingTimeToNextNodeSeconds());
            int reachedNodeIndex = Math.min(movement.getNextNodeIndex() - 1, pathNodes.size() - 1);
            Node reachedNode = pathNodes.get(reachedNodeIndex);
            car.setCurrentNode(reachedNode);
            car.setLng(reachedNode.getCoord().getX());
            car.setLat(reachedNode.getCoord().getY());
            if (movement.isComplete()) {
                car.setCurrentLink(pathLinks.get(pathLinks.size() - 1));
                car.setVehicleStatus(VehicleStatus.EMPTY);
            } else {
                car.setCurrentLink(pathLinks.get(movement.getNextNodeIndex() - 1));
            }
        }
    }

    /**
     * 仿真参数更新
     */
    public Integer statusUpdate(Map<Integer, MatchingValue> matchRes, BusNetwork busNetwork) throws IOException {

        Integer newTaxiPassengerCount = 0;

        // 记录仿真需要的数据
//        recordCarAndPassenger();

//        LOGGER.info(currentSecond + "\t" + vehicles.get(0).getId() + '\t' + vehicles.get(0));

        // Remove only successfully routed matches. passengerRouteUpdate has already
        // deleted failed actions from matchRes.
        List<Passenger> matchedPassengers = leftPassengers.stream()
                .filter(this::isTaxiPassenger)
                .filter(e -> matchRes.containsKey(e.getOrderId()))
                .collect(Collectors.toList());
        totalTraveledTaxiPassengerCount += matchedPassengers.size();
        totalTaxiPassengerWaitingTime += matchedPassengers.stream()
                .mapToLong(Passenger::getWaitingTime).sum();
        for (Passenger passenger : matchedPassengers) {
            // The match event must be committed before a possible zero-link
            // pickup, because TaxiKpiRecorder enforces that lifecycle ordering.
            SimUtil.recordTaxiMatched(passenger, currentTime);
            MatchingValue matchingValue = matchRes.get(passenger.getOrderId());
            if (matchingValue == null) {
                continue;
            }
            Car matchedCar = findTaxiVehicleById(matchingValue.getCarId());
            if (matchedCar != null
                    && matchedCar.getCurrentPassengerId() == passenger.getOrderId()
                    && matchedCar.getStatusList() != null
                    && !matchedCar.getStatusList().isEmpty()
                    && matchedCar.getStatusList().get(0) == VehicleStatus.DELIVERY) {
                // No pickup link exists: the car and passenger route start at
                // the same network node, so boarding occurs at match time.
                SimUtil.recordTaxiPickedUp(passenger, currentTime);
            }
        }
        leftPassengers.removeIf(e -> matchRes.containsKey(e.getOrderId()));

        // leftPassengers 去除私家车
        leftPassengers.removeIf(e -> e.getTravelPlans().get(0).getTravelPlan().get(0).equals(Travel.PRIVATE));
        // Start-of-step sampling: successful assignments already changed vehicle
        // states, while movement below has not yet occurred.
        SimUtil.recordTaxiVehicleSnapshot(vehicles, simulatorDelta);
        // Legacy time totals are kept for backwards-compatible text logs. New KPI
        // output uses explicit request events and vehicle-state seconds.
        totalTaxiPassengerPickupTime += simulatorDelta *
                vehicles.stream().filter(e -> e.getVehicleStatus().equals(VehicleStatus.PICKUP)).count();
        totalTraveledTaxiPassengerTripTime += simulatorDelta *
                vehicles.stream().filter(e -> e.getVehicleStatus().equals(VehicleStatus.DELIVERY)).count();

        moveTaxiVehicles();
        movePrivateCars();
        // 获取更多订单信息
        int intervalEnd = currentTime + simulatorDelta;
        for (int i = currentTime; i < intervalEnd; i++) {
            currentPassengers = taxiPassengers.remove(i);
            if (currentPassengers == null) {
                currentPassengers = Collections.emptyList();
            }
            newTaxiPassengerCount += currentPassengers.size();
            for (Passenger passenger : currentPassengers) {
                // These requests first become matchable at intervalEnd.
                passenger.setWaitingTime(Math.max(0, intervalEnd - passenger.getStartTime()));
                SimUtil.recordTaxiArrival(passenger);
            }
            leftPassengers.addAll(currentPassengers);
            List<Passenger> newPrivatePassengers = privatePassengers.remove(i);
            if (newPrivatePassengers != null) {
                leftPassengers.addAll(newPrivatePassengers);
            }
        }

        // delete finished private car
        privateCars.removeIf(privateCar -> privateCar.getVehicleStatus() == VehicleStatus.EMPTY);

        return newTaxiPassengerCount;
    }

    /**
     * decoupled from SimUtil.SpeedUpdate(), only records all link's current vehicle status
     *
     * @param busNetwork       the bus network class instance
     * @param current_time     current time of simulation
     * @param currentIteration current iteration of simulation
     */
    public void logTrafficFlow(BusNetwork busNetwork, int current_time, int currentIteration) {
        Map<String, List<String>> linkWithAllVehicleNums = linkWiseStatistics_Emission(
                busNetwork.getRunningBuses(), current_time);
        String fileName = System.getProperty("user.dir")
                + File.separator
                + config.getProperty("log.trafficflow.directory")
                + currentIteration + "-"
                + config.getProperty("log.trafficflow.filename");
        SimUtil.saveAsCSV(linkWithAllVehicleNums, fileName,
                config.getProperty("log.trafficflow.recordMode"));
    }

    public void logVehicleStatus(BusNetwork busNetwork, int current_time, int currentIteration) {
        Map<String, Map<Integer, List<String>>> vehicleStatistics =
                recordVehiclesStatistics(busNetwork.getRunningBuses(), current_time);
        String fileName = System.getProperty("user.dir")
                + File.separator
                + config.getProperty("log.vehicleStatistics.directory")
                + currentIteration + "-" + config.getProperty("log.vehicleStatistics.filename");
        SimUtil.vehicleStatusSaveAsCSV(vehicleStatistics, fileName,
                config.getProperty("log.vehicleStatistics.recordMode"));
    }

    public Map<String, List<String>> achieveLinkWithTransNum(BusNetwork busNetwork, int systemTime) {
        Map<String, List<String>> res = new HashMap<>();
        Map<String, List<Vehicle>> linkWithRunningVehicle = new HashMap<>();
        // achieve all links with car running
        Map<String, Integer> linkWithRunningTaxiNumber = new HashMap<>();
        SimUtil.analyzeTaxiInLinks(linkWithRunningTaxiNumber, linkWithRunningVehicle, vehicles);
        Map<String, List<Vehicle>> finalLinkWithRunningVehicle2 = linkWithRunningVehicle;
        linkWithRunningTaxiNumber.forEach((key, value) -> {
            List<String> carIdList = finalLinkWithRunningVehicle2.get(key).stream().map(e -> String.valueOf(e.getId())).collect(Collectors.toList());
            String carIdStr = String.join(",", carIdList);
            Link networdkLink = networkV2.network.getLinks().get(Id.createLinkId(key));
            if (!res.containsKey(String.valueOf(networdkLink.getAttributes().getAttribute("origid")))) {
                List<String> values = new ArrayList<>();
                values.add(String.valueOf(systemTime));
                values.add(carIdStr);
                values.add("0");
                values.add("0");
                values.add(String.valueOf(networdkLink.getFreespeed()));
                values.add(String.valueOf(networkV2.getLinkFreeSpeedMap().get(networdkLink.getId().toString())));
                res.put(String.valueOf(networdkLink.getAttributes().getAttribute("origid")), values);
            } else {
                List<String> values = res.get(String.valueOf(networdkLink.getAttributes().getAttribute("origid")));
                values.set(1, carIdStr);
            }
        });
        // achieve all links with bus running
        linkWithRunningVehicle = new HashMap<>();
        Map<String, Integer> linkWithRunningBusNumber = new HashMap<>();
        if (busNetwork != null) {
            analyzeBusInLinks(linkWithRunningBusNumber, linkWithRunningVehicle, busNetwork.getRunningBuses(), 1);
            Map<String, List<Vehicle>> finalLinkWithRunningVehicle = linkWithRunningVehicle;
            linkWithRunningBusNumber.forEach((key, value) -> {
                List<String> carIdList = finalLinkWithRunningVehicle.get(key).stream().map(e -> String.valueOf(e.getId())).collect(Collectors.toList());
                Link networdkLink = networkV2.network.getLinks().get(Id.createLinkId(key));
                String carIdStr = String.join(",", carIdList);
                if (!res.containsKey(String.valueOf(networdkLink.getAttributes().getAttribute("origid")))) {
                    List<String> values = new ArrayList<>();
                    values.add(String.valueOf(systemTime));
                    values.add("0");
                    values.add(carIdStr);
                    values.add("0");
                    values.add(String.valueOf(networdkLink.getFreespeed()));
                    values.add(String.valueOf(networkV2.getLinkFreeSpeedMap().get(networdkLink.getId().toString())));
                    res.put(String.valueOf(networdkLink.getAttributes().getAttribute("origid")), values);
                } else {
                    List<String> values = res.get(String.valueOf(networdkLink.getAttributes().getAttribute("origid")));
                    values.set(2, carIdStr);
                }
            });
        }
        // achieve all links with private car running
        linkWithRunningVehicle = new HashMap<>();
        Map<String, Integer> linkWithRunningPrivateNumber = new HashMap<>();
        analyzePrivateCarInLinks(linkWithRunningPrivateNumber, linkWithRunningVehicle, privateCars);
        Map<String, List<Vehicle>> finalLinkWithRunningVehicle1 = linkWithRunningVehicle;
        linkWithRunningPrivateNumber.forEach((key, value) -> {
            List<String> carIdList = finalLinkWithRunningVehicle1.get(key).stream().map(e -> String.valueOf(e.getId())).collect(Collectors.toList());
            Link networdkLink = networkV2.network.getLinks().get(Id.createLinkId(key));
            String carIdStr = String.join(",", carIdList);
            if (!res.containsKey(String.valueOf(networdkLink.getAttributes().getAttribute("origid")))) {
                List<String> values = new ArrayList<>();
                values.add(String.valueOf(systemTime));
                values.add("0");
                values.add("0");
                values.add(carIdStr);
                values.add(String.valueOf(networdkLink.getFreespeed()));
                values.add(String.valueOf(networkV2.getLinkFreeSpeedMap().get(networdkLink.getId().toString())));
                res.put(String.valueOf(networdkLink.getAttributes().getAttribute("origid")), values);
            } else {
                List<String> values = res.get(String.valueOf(networdkLink.getAttributes().getAttribute("origid")));
                values.set(3, carIdStr);
            }
        });

        return res;
    }

    public Map<String, List<String>> achieveLinkWithTransNum_TrafficFlow_Taxi(int systemTime) {
        // TODO: first add values.add(String.valueOf(networdkLink.getFreespeed())); to get link speed and write out
        // TODO: then, include bus and private car
        Map<String, List<String>> res = new HashMap<>();
        Map<String, List<Vehicle>> linkWithRunningVehicle = new HashMap<>();
        // achieve all links with car running
        Map<String, Integer> linkWithRunningTaxiNumber = new HashMap<>();
        Map<String, Coord> linkWithRunningTaxiCoord = new HashMap<>();
        SimUtil.analyzeTaxiInLinks(
                linkWithRunningTaxiNumber, linkWithRunningVehicle, vehicles, linkWithRunningTaxiCoord);
        Map<String, List<Vehicle>> finalLinkWithRunningVehicle2 = linkWithRunningVehicle;
        linkWithRunningTaxiNumber.forEach((key, value) -> {
            List<String> carStatusList = finalLinkWithRunningVehicle2.get(key).stream()
                    .filter(vehicle -> vehicle instanceof Car)  // Ensure it's an instance of Car
                    .map(vehicle -> {
                        Car car = (Car) vehicle;  // Safe cast after checking
                        return car.getVehicleStatus().toString();  // Access Car-specific method
                    })
                    .collect(Collectors.toList());
            Link networkLink = networkV2.network.getLinks().get(Id.createLinkId(key));
            if (!res.containsKey(String.valueOf(networkLink.getAttributes().getAttribute("origid")))) {
                List<String> values = new ArrayList<>();
                values.add(String.valueOf(systemTime));
                // Add coordinates of this link
                values.add(String.valueOf(linkWithRunningTaxiCoord.get(key).getX()));
                values.add(String.valueOf(linkWithRunningTaxiCoord.get(key).getY()));
                // get count of each status
                Map<String, Long> counts = carStatusList.stream()
                        .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
                long deliveryCount = counts.getOrDefault("DELIVERY", 0L);
                long pickupCount = counts.getOrDefault("PICKUP", 0L);
                long cruisingCount = counts.getOrDefault("CRUISING", 0L);
                long emptyCount = counts.getOrDefault("EMPTY", 0L);
                values.add(String.valueOf(deliveryCount));
                values.add(String.valueOf(pickupCount));
                values.add(String.valueOf(cruisingCount));
                values.add(String.valueOf(emptyCount));
                res.put(String.valueOf(networkLink.getAttributes().getAttribute("origid")), values);
            }
        });
        return res;
    }

    public Map<String, List<String>> linkWiseStatistics_Emission(
            Map<String, ArrayDeque<Bus>> runningBuses, int systemTime) {
        // TODO: first add values.add(String.valueOf(networdkLink.getFreespeed())); to get link speed and write out
        // TODO: then, include bus and private car
        Map<String, List<String>> res = new HashMap<>();

        // taxi statistics
        Map<String, List<Vehicle>> linkWithRunningVehicle = new HashMap<>();
        // achieve all links with car running
        Map<String, Integer> linkWithRunningTaxiNumber = new HashMap<>(); // link id: number of certain vehicles
        Map<String, Coord> linkWithRunningTaxiCoord = new HashMap<>(); //  link id: coordinate of that link
        SimUtil.analyzeTaxiInLinks(
                linkWithRunningTaxiNumber, linkWithRunningVehicle, vehicles, linkWithRunningTaxiCoord);
        // Lambda expression requires eventually final variables, this is just a trick
        Map<String, List<Vehicle>> finalLinkWithRunningVehicle1 = linkWithRunningVehicle;
        linkWithRunningTaxiNumber.forEach((key, value) -> {
            List<String> carStatusList = finalLinkWithRunningVehicle1.get(key).stream()
                    .filter(vehicle -> vehicle instanceof Car)  // Ensure it's an instance of Car
                    .map(vehicle -> {
                        Car car = (Car) vehicle;  // Safe cast after checking
                        return car.getVehicleStatus().toString();  // Access Car-specific method
                    })
                    .collect(Collectors.toList());
            Link networkLink = networkV2.network.getLinks().get(Id.createLinkId(key));
            if (!res.containsKey(String.valueOf(networkLink.getAttributes().getAttribute("origid")))) {
                List<String> values = new ArrayList<>();
                values.add(String.valueOf(systemTime));
                // Add coordinates of this link
                values.add(String.valueOf(linkWithRunningTaxiCoord.get(key).getX()));
                values.add(String.valueOf(linkWithRunningTaxiCoord.get(key).getY()));
                values.add(String.valueOf(networkLink.getFromNode().getCoord().getX()));
                values.add(String.valueOf(networkLink.getFromNode().getCoord().getY()));
                values.add(String.valueOf(networkLink.getToNode().getCoord().getX()));
                values.add(String.valueOf(networkLink.getToNode().getCoord().getY()));
                // get count of each status
                Map<String, Long> counts = carStatusList.stream()
                        .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
                long deliveryCount = counts.getOrDefault("DELIVERY", 0L);
                long pickupCount = counts.getOrDefault("PICKUP", 0L);
                long cruisingCount = counts.getOrDefault("CRUISING", 0L);
                long emptyCount = counts.getOrDefault("EMPTY", 0L);
                values.add(String.valueOf(deliveryCount));
                values.add(String.valueOf(pickupCount));
                values.add(String.valueOf(cruisingCount));
                values.add(String.valueOf(emptyCount));
                values.add(String.valueOf(deliveryCount + pickupCount + cruisingCount + emptyCount)); // total taxi
                values.add("0"); // private count
                values.add("0"); // bus count
                values.add(String.valueOf(networkLink.getFreespeed()));
                values.add(String.valueOf(networkV2.getLinkFreeSpeedMap().get(networkLink.getId().toString())));
                // TODO: add statistic for each module below
                res.put(String.valueOf(networkLink.getAttributes().getAttribute("origid")), values);
            }
        });

        // TODO: add statistic for each module below
        // private car statistics
        linkWithRunningVehicle = new HashMap<>();
        Map<String, Integer> linkWithRunningPrivateNumber = new HashMap<>(); // link id: number of certain vehicles
        SimUtil.analyzePrivateCarInLinks(
                linkWithRunningPrivateNumber, linkWithRunningVehicle, privateCars);
        // Lambda expression requires eventually final variables, this is just a trick
        Map<String, List<Vehicle>> finalLinkWithRunningVehicle2 = linkWithRunningVehicle;
        linkWithRunningPrivateNumber.forEach((key, value) -> {
            List<String> carIdList = finalLinkWithRunningVehicle2.get(key)
                    .stream()
                    .map(e -> String.valueOf(e.getId()))
                    .collect(Collectors.toList());
            Link networkLink = networkV2.network.getLinks().get(Id.createLinkId(key));
            if (!res.containsKey(String.valueOf(networkLink.getAttributes().getAttribute("origid")))) {
                // since taxi has been processed above, if there is a link not added to "res", then it contains no taxi
                List<String> values = new ArrayList<>();
                values.add(String.valueOf(systemTime));
                // Add coordinates of this link
                values.add(String.valueOf(linkWithRunningTaxiCoord.get(key).getX()));
                values.add(String.valueOf(linkWithRunningTaxiCoord.get(key).getY()));
                values.add(String.valueOf(networkLink.getFromNode().getCoord().getX()));
                values.add(String.valueOf(networkLink.getFromNode().getCoord().getY()));
                values.add(String.valueOf(networkLink.getToNode().getCoord().getX()));
                values.add(String.valueOf(networkLink.getToNode().getCoord().getY()));
                // get count of each status
                values.add("0"); // delivery count
                values.add("0"); // cruising count
                values.add("0"); // pickup count
                values.add("0"); // empty count
                values.add("0"); // total taxi count
                values.add(String.valueOf(carIdList.size())); // private count
                values.add("0"); // bus count
                values.add(String.valueOf(networkLink.getFreespeed()));
                values.add(String.valueOf(networkV2.getLinkFreeSpeedMap().get(networkLink.getId().toString())));
                // TODO: add statistic for each module below
                res.put(String.valueOf(networkLink.getAttributes().getAttribute("origid")), values);
            } else {
                List<String> values = res.get(String.valueOf(networkLink.getAttributes().getAttribute("origid")));
                values.set(6, String.valueOf(carIdList.size()));
                // only modify the count of private car
            }
        });

        linkWithRunningVehicle = new HashMap<>();
        Map<String, Integer> linkWithRunningBusNumber = new HashMap<>();
        SimUtil.analyzeBusInLinks(
                linkWithRunningBusNumber, linkWithRunningVehicle, runningBuses,
                Integer.parseInt(config.getProperty("simulation.bus.busSpeedCalculationWeight")));
        Map<String, List<Vehicle>> finalLinkWithRunningVehicle3 = linkWithRunningVehicle;
        linkWithRunningBusNumber.forEach((key, value) -> {
            List<String> carIdList = finalLinkWithRunningVehicle3.get(key)
                    .stream()
                    .map(e -> String.valueOf(e.getId()))
                    .collect(Collectors.toList());
            Link networkLink = networkV2.network.getLinks().get(Id.createLinkId(key));
            if (!res.containsKey(String.valueOf(networkLink.getAttributes().getAttribute("origid")))) {
                // since taxi has been processed above, if there is a link not added to "res", then it contains no taxi
                List<String> values = new ArrayList<>();
                values.add(String.valueOf(systemTime));
                // Add coordinates of this link
                values.add(String.valueOf(linkWithRunningTaxiCoord.get(key).getX()));
                values.add(String.valueOf(linkWithRunningTaxiCoord.get(key).getY()));
                values.add(String.valueOf(networkLink.getFromNode().getCoord().getX()));
                values.add(String.valueOf(networkLink.getFromNode().getCoord().getY()));
                values.add(String.valueOf(networkLink.getToNode().getCoord().getX()));
                values.add(String.valueOf(networkLink.getToNode().getCoord().getY()));
                // get count of each status
                values.add("0"); // delivery count
                values.add("0"); // cruising count
                values.add("0"); // pickup count
                values.add("0"); // empty count
                values.add("0"); // total taxi count
                values.add("0"); // private count
                values.add(String.valueOf(carIdList.size())); // bus count
                values.add(String.valueOf(networkLink.getFreespeed()));
                values.add(String.valueOf(networkV2.getLinkFreeSpeedMap().get(networkLink.getId().toString())));
                // TODO: add statistic for each module below
                res.put(String.valueOf(networkLink.getAttributes().getAttribute("origid")), values);
            } else {
                List<String> values = res.get(String.valueOf(networkLink.getAttributes().getAttribute("origid")));
                values.set(7, String.valueOf(carIdList.size()));
                // only modify the count of private car
            }
        });
        return res;
    }


    // TODO: call this function and store result. Moreover, find ways to record OD
    public  Map<String, Map<Integer, List<String>>> recordVehiclesStatistics(
            Map<String, ArrayDeque<Bus>> runningBuses, int systemTime) {
        Map<String, Map<Integer, List<String>>> res = new HashMap<>();
        Map<Integer, List<String>> taxiStatistics = new HashMap<>();
        Map<Integer, List<String>> privateCarStatistics = new HashMap<>();
        Map<Integer, List<String>> busStatistics = new HashMap<>();
        res.put("Taxi", new HashMap<>());
        res.put("Private Car", new HashMap<>());

        vehicles.forEach(car -> {
            List<String> values = new ArrayList<>();
            values.add(String.valueOf(systemTime)); // current time
            values.add(String.valueOf(car.getId()));
            values.add(String.valueOf(car.getLng())); // link's coordinate
            values.add(String.valueOf(car.getLat())); // link's coordinate
            values.add(String.valueOf(car.getCurrentNode().getId())); // car's current position
            values.add(car.getCurrentLink() == null ?
                    "None" : String.valueOf(car.getCurrentLink().getId())); // car's current link
            values.add(String.valueOf(car.getVehicleStatus())); // record status, can be used to compute OD
            // record vehicle speed instead
            values.add(String.valueOf(car.getSpeed()));
//            if (car.getCurrentLink() != null) {
//                values.add(String.valueOf(car.getCurrentLink().getFreespeed()));
//            } else {
//                List<Link> outLinks = new ArrayList<>(car.getCurrentNode().getOutLinks().values());
//                if (outLinks.size() > 0) {
//                    values.add(String.valueOf(outLinks.get(0).getFreespeed()));
//                } else {
//                    values.add(String.valueOf(new ArrayList<>(
//                            car.getCurrentNode().getInLinks().values()).get(0).getFreespeed()));
//                }
//            }
            taxiStatistics.put(car.getId(), values);

        });

        privateCars.forEach(privateCar -> {
            List<String> values = new ArrayList<>();
            values.add(String.valueOf(systemTime)); // current time
            values.add(String.valueOf(privateCar.getId()));
            values.add(String.valueOf(privateCar.getLng())); // link's coordinate
            values.add(String.valueOf(privateCar.getLat())); // link's coordinate
            values.add(String.valueOf(privateCar.getCurrentNode().getId())); // car's current position
            values.add(privateCar.getCurrentLink() == null ?
                    "None" : String.valueOf(privateCar.getCurrentLink().getId())); // car's current link
            values.add(String.valueOf(privateCar.getVehicleStatus())); // record status, can be used to compute OD
            // record vehicle speed instead
            values.add(String.valueOf(privateCar.getSpeed()));
//            if (privateCar.getCurrentLink() != null) {
//                values.add(String.valueOf(privateCar.getCurrentLink().getFreespeed()));
//            } else {
//                List<Link> outLinks = new ArrayList<>(privateCar.getCurrentNode().getOutLinks().values());
//                if (outLinks.size() > 0) {
//                    values.add(String.valueOf(outLinks.get(0).getFreespeed()));
//                } else {
//                    values.add(String.valueOf(new ArrayList<>(
//                            privateCar.getCurrentNode().getInLinks().values()).get(0).getFreespeed()));
//                }
//            }
            privateCarStatistics.put(privateCar.getId(), values);
        });

        runningBuses.forEach((routeId, busList) -> {
            busList.forEach(bus -> {
                List<String> values = new ArrayList<>();
                values.add(String.valueOf(systemTime)); // current time
                values.add(String.valueOf(bus.getId()));
                values.add(String.valueOf(bus.getLng())); // link's coordinate
                values.add(String.valueOf(bus.getLat())); // link's coordinate
//                values.add(String.valueOf(bus.getCurrentNode().getId())); // bus's current position
                // TODO: fix bus currentNode
                values.add(String.valueOf(bus.getCurrentNode() == null ?
                        0 : bus.getCurrentNode().getId())); // bus's current position
                values.add(bus.getCurrentLink() == null ?
                        "None" : String.valueOf(bus.getCurrentLink().getId())); // bus's current link
                values.add(String.valueOf(bus.getStatus())); // record status, can be used to compute OD
                // record vehicle speed instead
                values.add(String.valueOf(bus.getSpeed()));
//                if (bus.getCurrentLink() != null) {
//                    values.add(String.valueOf(bus.getCurrentLink().getFreespeed()));
//                } else {
//                    if (bus.getCurrentNode() == null) {
//                        values.add(String.valueOf(0));
//                    } else {
//                        List<Link> outLinks = new ArrayList<>(bus.getCurrentNode().getOutLinks().values());
//                        if (outLinks.size() > 0) {
//                            values.add(String.valueOf(outLinks.get(0).getFreespeed()));
//                        } else {
//                            values.add(String.valueOf(new ArrayList<>(
//                                    bus.getCurrentNode().getInLinks().values()).get(0).getFreespeed()));
//                        }
//                    }
//
//                }
                values.add(routeId); // Add the route ID for each bus
                busStatistics.put(bus.getId(), values);
            });
        });

        res.put("Taxi", taxiStatistics);
        res.put("Private Car", privateCarStatistics);
        res.put("Bus", busStatistics);
        return res;
    }

    public void recordCarAndPassenger() throws IOException {
        List<List<String>> vehicleInfos = new ArrayList<>();
        vehicles.forEach(vehicle -> {
            String vehicleId = String.valueOf(vehicle.getId());
            int currentIndex = vehicle.getNextNodeIndex() - 1;
            List<String> vehicleInfo = new ArrayList<>();
            vehicleInfo.add(vehicleId);
            vehicleInfo.add(String.valueOf(this.currentTime));
            vehicleInfo.add(vehicle.getStatusList().get(currentIndex).name());
            vehicleInfo.add(vehicle.getLng() + "\t" + vehicle.getLat());
            vehicleInfo.add(String.valueOf(vehicle.getPassengerIdList().get(currentIndex)));
            vehicleInfo.add("taxi");
            vehicleInfos.add(vehicleInfo);
        });
        privateCars.forEach(vehicle -> {
            String vehicleId = String.valueOf(vehicle.getId());
            int currentIndex = vehicle.getNextNodeIndex() - 1;
            List<String> vehicleInfo = new ArrayList<>();
            if (vehicle.getVehicleStatus().equals(VehicleStatus.EMPTY)) {
                return;
            } else {
                vehicleInfo.add(vehicleId);
                vehicleInfo.add(String.valueOf(this.currentTime));
                vehicleInfo.add(vehicle.getStatusList().get(currentIndex).name());
                vehicleInfo.add(vehicle.getLng() + "\t" + vehicle.getLat());
                vehicleInfo.add(String.valueOf(vehicle.getPassengerIdList().get(currentIndex)));
                vehicleInfo.add("private_car");
            }
            vehicleInfos.add(vehicleInfo);
        });
//        SimUtil.writeVehicleInfoToCsv(vehicleInfos);
    }

    /**
     * 仿真器具体执行步骤 ac
     *
     * @return {@link Map}<{@link String}, {@link String}>
     */
    public void routingStep(List<Passenger> leftPassengers) {
        // 当前travelPlan设置taxi
        leftPassengers.forEach(passenger -> {
            TravelPlan travelPlan = new TravelPlan();
            travelPlan.setTravelPlan(Collections.singletonList(Travel.TAXI));
            travelPlan.setTravelPrice(Collections.singletonList(10.0));
            passenger.setTravelPlans(Collections.singletonList(travelPlan));
        });
    }

    /**
     * 仿真器具体执行步骤：司机巡游
     *
     * @return {@link Map}<{@link String}, {@link String}>
     */
    public void cruisingStep() throws InterruptedException {
        // 已经在巡游的车不重新巡游
        int cruisingInterval = Integer.parseInt(
                config.getProperty("simulation.cruisingInterval"));
        // Filter before submitting. With the full 24,000-row fleet, submitting
        // ineligible taxis still overfilled the bounded executor queue.
        List<Car> carList = achieveEmptyCar().stream()
                .filter(car -> (currentTime - car.getCruisingTime()) >= cruisingInterval)
                .collect(Collectors.toList());
        int side = SimUtil.side;
        CountDownLatch countDownLatch = new CountDownLatch(carList.size());
        for (Car car : carList) {
            cruisingThreadPoolExecutor.submit(() -> {
                try {
                    int random_number;
                    if (config.getProperty("simulation.cruisingMode").equals("nearby")) {
                        List<Integer> targetGridId = new ArrayList<>();
                        int gridId = car.getRegionId();
                        if (((gridId - 1) / side) == (gridId / side) && (gridId - 1 > 0)) {
                            if (!gridToNode.get(gridId - 1).isEmpty()) {
                                targetGridId.add(gridId - 1);
                            }
                        }
                        if (((gridId + 1) / side) == (gridId / side) && (gridId + 1 < side * side)) {
                            if (!gridToNode.get(gridId + 1).isEmpty()) {
                                targetGridId.add(gridId + 1);
                            }
                        }
                        if ((gridId + side) < side * side) {
                            if (!gridToNode.get(gridId + side).isEmpty()) {
                                targetGridId.add(gridId + side);
                            }
                        }
                        if ((gridId - side) > 0) {
                            if (!gridToNode.get(gridId - side).isEmpty()) {
                                targetGridId.add(gridId - side);
                            }
                        }
                        // 获取相邻随机格子
                        if (!targetGridId.isEmpty()) {
                            random_number = targetGridId.get(RANDOM.nextInt(targetGridId.size()));
                        } else {
                            if (nonEmptyGridIds.isEmpty()) {
                                return;
                            }
                            random_number = nonEmptyGridIds.get(RANDOM.nextInt(nonEmptyGridIds.size()));
                        }
                        List<Node> nodesList = gridToNode.get(random_number);
                        Node cruisingNode = nodesList.get(RANDOM.nextInt(nodesList.size()));
                        Coord carCoord = new Coord(car.getLng(), car.getLat());
                        Node startNode = NetworkUtils.getNearestNode(networkV2.network, carCoord);
                        // 多线程避免线程之间共用上下文导致死锁
                        TravelTime travelTime = new FreeSpeedTravelTime();
                        TravelDisutility travelDisutility = new OnlyTimeDependentTravelDisutility(travelTime);
                        LeastCostPathCalculator router = new DijkstraFactory().createPathCalculator(networkV2.network, travelDisutility, travelTime);
                        LeastCostPathCalculator.Path cruisingPath =
                                router.calcLeastCostPath(startNode, cruisingNode, 0, null, null);

                        if (cruisingPath == null || CollectionUtils.isEmpty(cruisingPath.links)) {
                            // 巡航失败
                            return;
                        }
                        List<Node> routeNodes = new ArrayList<>(cruisingPath.nodes);
                        List<Link> routeLinks = new ArrayList<>(cruisingPath.links);
                        List<Double> distanceToNextNodes =
                                cruisingPath.links.stream().map(Link::getLength).collect(Collectors.toList());
                        List<VehicleStatus> vehicleStatuses = new ArrayList<>();
                        List<Long> passengerId = new ArrayList<>();
                        for (int i = 0; i < routeLinks.size(); i++) {
                            vehicleStatuses.add(VehicleStatus.CRUISING);
                            passengerId.add(-1L);
                        }
                        double speed = car.getSpeed() > 0 ? car.getSpeed() : DEFAULT_SPEED;
                        car.setItineraryNodeIdList(routeNodes);
                        car.setItineraryLinkList(routeLinks);
                        car.setDistanceList(distanceToNextNodes);
                        car.setStatusList(vehicleStatuses);
                        car.setPassengerIdList(passengerId);
                        car.setNextNodeIndex(1);
                        car.setTimeToNextNode(routeLinks.get(0).getLength() / speed);
                        car.setCurrentNode(routeNodes.get(0));
                        car.setCurrentLink(routeLinks.get(0));
                        car.setCurrentLinkProgressed(false);
                        car.setVehicleStatus(VehicleStatus.CRUISING);
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                } finally {
                    countDownLatch.countDown();
                }
            });
        }
        countDownLatch.await();
    }

    public void repositionStep() {
        List<Car> carList = achieveNoMatchedCar();
        int side = SimUtil.side;
        for (Car car : carList) {
            int random_number;
            random_number = RANDOM.nextInt(side * side);
            List<Node> nodesList = gridToNode.get(random_number);
            Node cruisingNode = nodesList.get(RANDOM.nextInt(nodesList.size()));
            Coord carCoord = new Coord(car.getLng(), car.getLat());
            Node startNode = NetworkUtils.getNearestNode(networkV2.network, carCoord);
            LeastCostPathCalculator.Path cruisingPath =
                    router.calcLeastCostPath(startNode, cruisingNode, 0, null, null);
            car.setItineraryNodeIdList(cruisingPath.nodes);
        }

    }

    /**
     * 初始化仿真参数
     */
    public void reset() throws IOException {
        // 读入路网数据
        this.currentTime = 0;
        loadNetwork();

        PrivateCarService.networkV2 = this.networkV2;
        TaxiCarService.networkV2 = this.networkV2;

        this.totalSteps = (Integer.parseInt(config.getProperty("simulation.tEnd"))
                - Integer.parseInt(config.getProperty("simulation.tInitial")))
                / Integer.parseInt(config.getProperty("simulation.deltaT"));
        this.simulatorDelta = Integer.parseInt(config.getProperty("simulation.deltaT"));
        this.maxWaitingTime = Integer.parseInt(config.getProperty("simulation.maxWaitingTime"));
        // 读入司机和订单信息

        vehicles = supplyInput.loadSupply(System.getProperty("user.dir")
                        + File.separator + config.getProperty("file.taxi.driver"), config, networkV2);

        System.out.println("All vehicles count = " + vehicles.size());

        // FIXME: modify allPassengers to taxiPassengers
        // FIXME: match return value

        Map<Travel, Map<Integer, List<Passenger>>> allPassengerTypes =
                demandInput.loadDemand(System.getProperty("user.dir")
                        + File.separator + config.getProperty("file.taxi.request"), config);

        taxiPassengers = allPassengerTypes.get(Travel.TAXI);
        privatePassengers = allPassengerTypes.get(Travel.PRIVATE);

//        long startTime, endTime;
//        startTime = System.nanoTime();
//        precomputePrivateCars(privatePassengers);
//        endTime = System.nanoTime();
//        System.out.println((endTime - startTime) / 1e9 + " s");

        // TODO: markmark

        // precompute all private passenger's
        PreProcessLandmarks preProcessLandmarks = new PreProcessLandmarks(travelDisutility);
        preProcessLandmarks.setNumberOfThreads(1);
        preProcessLandmarks.run(networkV2.network);
        Simulator.preProcessData.put(networkV2.network, preProcessLandmarks);
        PreProcessDijkstra preProcessDijkstra = new PreProcessDijkstra();
        preProcessDijkstra.run(networkV2.network);
        PreProcessEuclidean preProcessEuclidean = new PreProcessEuclidean(travelDisutility);
        preProcessEuclidean.run(networkV2.network);
        Simulator.preProcessEuclideanMap.put(networkV2.network, preProcessEuclidean);
//        Simulator.preProcessData2.put(Simulator.networkV2.network, preProcessDijkstra);
        // 新增link长度信息
//        addLinkLength();
    }


    /**
     * 功能描述：根据出行计划选择司机更新方式
     *
     * @param matchingActions
     * @return int
     */
    public int passengerRouteUpdate(Map<Integer, MatchingValue> matchingActions) throws InterruptedException {
        AtomicInteger unFinishedOrderNum = new AtomicInteger();
        List<List<Integer>> res = recordMatchRes.get(currentTime);
        if (res == null) {
            res = new ArrayList<>();
        }
        List<Integer> failMatch = new CopyOnWriteArrayList<>();
        // Resolve entities once per step, not once per matched order. The old
        // code rebuilt a ~24k-car HashMap inside every worker.
        Map<Integer, Passenger> passengerById = achieveNoMatchedPassengers();
        Map<Integer, Car> availableCarById = achieveNoMatchedCarMap();
        CountDownLatch countDownLatch = new CountDownLatch(matchingActions.size());
        for (Map.Entry<Integer, MatchingValue> action : matchingActions.entrySet()) {
            List<List<Integer>> finalRes = res;
            taxiThreadPoolExecutor.submit(() -> {
                try {
                    int passengerId = action.getKey();
                    MatchingValue matchingValue = action.getValue();
//                    unFinishedOrderNum
//                            .addAndGet(SERVICE.get(matchingValue.getTravelPlan().getTravelPlan().get(0).name())
//                                    .carStatusUpdate(this, finalRes, failMatch, passengerId, matchingValue.getCarId()));
                    unFinishedOrderNum
                            .addAndGet(taxiCarService
                                    .carStatusUpdate(this, finalRes, failMatch,
                                            passengerById.get(passengerId),
                                            availableCarById.get(matchingValue.getCarId())));
                } finally {
                    countDownLatch.countDown();
                }
            });
        }
        countDownLatch.await();
        recordMatchRes.put(currentTime, res);
        // 移除匹配失败的
        failMatch.forEach(matchingActions::remove);
        return unFinishedOrderNum.get();

    }

    public Integer handlePrivateOrder(Map<Integer, TravelPlan> routingObservations, Map<Integer, Passenger> passengerMap) throws InterruptedException {
        // TODO: 从SmartSimLauncher每一轮会call，主要作用在于在这里创建新的私家车。到这一步已经筛选出了当前time step的private car集合
        // 如果是私家车，自动给乘客分配一辆私家车
        List<Passenger> privatePassenger = passengerMap.values().stream()
                .filter(
                        passenger -> routingObservations.get(passenger.getOrderId()).getTravelPlan().contains(Travel.PRIVATE))
                .collect(Collectors.toList());
        // 为私家车自动分配一辆车
        Queue<PrivateCar> newPrivateCars = new ConcurrentLinkedQueue<>();
        // 新增私家车的多线程处理

        CountDownLatch countDownLatch = new CountDownLatch(privatePassenger.size());
        privatePassenger.forEach(passenger -> {
            privateThreadPoolExecutor.submit(() -> {
                try {
                    PrivateCar car = new PrivateCar();
                    car.setSpeed(Simulator.DEFAULT_SPEED);
                    car.setId(passenger.getOrderId());
                    boolean matchRes = privateCarService.carStatusUpdate(passenger, car);
                    if (matchRes) {
                        newPrivateCars.add(car);
                    }
                } finally {
                    countDownLatch.countDown();
                }
            });
        });
        countDownLatch.await();
        privateCars.addAll(newPrivateCars);
        privateCount += newPrivateCars.size();
        return newPrivateCars.size();
    }

    private void precomputePrivateCars(Map<Integer, List<Passenger>> privatePassengers) {
        int availableProcessors = Runtime.getRuntime().availableProcessors();
        ThreadPoolExecutor tempThreadPoolExecutor =
                (ThreadPoolExecutor) Executors.newFixedThreadPool(availableProcessors + 1);
        System.out.println("avaliable processors: " + availableProcessors);

        List<Passenger> privatePassengersList = privatePassengers.values().stream()
                .flatMap(List::stream)
                .collect(Collectors.toList());

        try {
            CountDownLatch countDownLatch = new CountDownLatch(privatePassengers.values().size());
            privatePassengersList.forEach(passenger -> {
                tempThreadPoolExecutor.submit(() -> {
                    try {
                        PrivateCar privateCar = new PrivateCar();
                        privateCar.setSpeed(Simulator.DEFAULT_SPEED);
                        privateCar.setId(passenger.getOrderId());
                        boolean matchRes = privateCarService.carStatusUpdate(passenger, privateCar);
                        if (matchRes) {
                            preprocessedPrivateCars.add(privateCar);
                        }
                    } finally {
                        countDownLatch.countDown();
                    }
                });
            });
            countDownLatch.await();
        } catch (InterruptedException e) {
            LOGGER.error("InterruptedException in precomputing private cars: {}", e);
        }
        System.out.println("length of privateCars: " + preprocessedPrivateCars.size());
        tempThreadPoolExecutor.shutdown();
    }

    public void shutdownSimulatorThreadPools() {

        List<ThreadPoolExecutor> pools = Arrays.asList(
                taxiThreadPoolExecutor,
                privateThreadPoolExecutor,
                cruisingThreadPoolExecutor
        );

        for (ThreadPoolExecutor pool : pools) {
            if (pool == null) {
                continue;                       // already cleared
            }

            pool.shutdown();                    // reject new tasks
            try {
                // wait for ongoing tasks to finish
                if (!pool.awaitTermination(1, TimeUnit.SECONDS)) {
                    pool.shutdownNow();         // cancel remaining tasks
                    if (!pool.awaitTermination(11, TimeUnit.SECONDS)) {
                        System.err.println("Pool " + pool +
                                " did not terminate cleanly.");
                    }
                }
            } catch (InterruptedException ie) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }

        // Help GC and avoid accidental reuse
        taxiThreadPoolExecutor = null;
        privateThreadPoolExecutor = null;
        cruisingThreadPoolExecutor = null;
    }

}
