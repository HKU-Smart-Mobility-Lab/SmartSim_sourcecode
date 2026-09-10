package EntityModule.Transportation;

import EntityModule.Facilities.BusStation;
import MainFunction.Simulator;
import OSMModule.NetworkV2;
import com.opencsv.CSVReader;
import com.opencsv.exceptions.CsvException;
import com.opencsv.exceptions.CsvValidationException;
import lombok.Getter;
import lombok.Setter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.checkerframework.checker.units.qual.N;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.router.DijkstraFactory;
import org.matsim.core.router.costcalculators.OnlyTimeDependentTravelDisutility;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;
import org.matsim.core.trafficmonitoring.FreeSpeedTravelTime;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.*;

@Setter
@Getter
public class BusFactory {

    private static final Logger logger = LogManager.getLogger(BusFactory.class);

    private int currentTime;

    private int deltaT;

    private Map<String, Integer> timeToNextBus;

    private LeastCostPathCalculator router;

    /**
     * Schedule of bus dispatch. Assume 15min dispatch at first
     */
    private Map<String, Integer> initialTimes;

    private Map<String, LinkedList<Node>> busRoutePlanStationNode;

    private Map<String, LinkedList<String>> busRoutePlanStationName;

    private Properties config;

    /**
     * top layer key is Route ID, next layer is all of each route's station names except origin
     * using the routePlanStationName to find the correct sequence and query the path that should be used next for bus
     */
    private Map<String, Map<String, LeastCostPathCalculator.Path>> routeShortestPathDatabase;

    /**
     * Same as the busStationMap in BusNetwork, used for creating new bus.
     */
    public Map<String, BusStation> busStationMap;

    private List<Integer> busHeadways;

    private final int DEFAULT_SPEED = 17;

    private static int idCounter = 0;

    public BusFactory(Properties config, Map<String, BusStation> stationMap, NetworkV2 networkV2) {
        this.config = config;
        this.deltaT = Integer.parseInt(this.config.getProperty("simulation.deltaT"));
        this.busStationMap = stationMap;
        TravelTime travelTime = new FreeSpeedTravelTime();
        TravelDisutility travelDisutility = new OnlyTimeDependentTravelDisutility(travelTime);
        this.router = new DijkstraFactory().createPathCalculator(networkV2.network, travelDisutility, travelTime);
        this.busRoutePlanStationName = new HashMap<>();
        this.busRoutePlanStationNode = new HashMap<>();
        this.currentTime = Integer.parseInt(this.config.getProperty("simulation.tInitial"));
        try {
            readRoutePlan();
        } catch (Exception e) {
            logger.error("Error reading bus route xml file: ", e);
        }
        initializeBusDispatch();
        initializeShortestPaths();
        initializeBusHeadways();
    }

    private void initializeBusHeadways() {
        String filePath = System.getProperty("user.dir")
                + File.separator + config.getProperty("file.bus.busHeadway");
        this.busHeadways = new ArrayList<>();

        try (CSVReader reader = new CSVReader(new FileReader(filePath))) {
            List<String[]> allRows = reader.readAll();

            if (allRows.isEmpty()) {
                System.out.println("CSV file is empty.");
                return;
            }

            String[] headers = allRows.get(0);
            int headwayIndex = -1;

            // Find the index of the "headway" column
            for (int i = 0; i < headers.length; i++) {
                if ("headway".equalsIgnoreCase(headers[i])) {
                    headwayIndex = i;
                    break;
                }
            }

            if (headwayIndex == -1) {
                throw new CsvValidationException("Headway column not found.");
            }

            // Read each row starting from the second row
            for (int i = 1; i < allRows.size(); i++) {
                String[] line = allRows.get(i);
                this.busHeadways.add(Integer.parseInt(line[headwayIndex]) * 60);
            }
        } catch (IOException | CsvException e) {
            logger.error(e.getMessage());
        }
    }

    private void readRoutePlan() throws Exception {
        File folder = new File(System.getProperty("user.dir")
                + File.separator + config.getProperty("file.bus.busRouteDirectory"));
        File[] listOfFiles = folder.listFiles();

        for (File file : listOfFiles) {
            if (file.isFile() && file.getName().endsWith(".xml")) {
                DocumentBuilderFactory dbFactory = DocumentBuilderFactory.newInstance();
                DocumentBuilder dBuilder = dbFactory.newDocumentBuilder();
                Document doc = dBuilder.parse(file);
                doc.getDocumentElement().normalize();

                // Extract Route ID
                String routeId = doc.getDocumentElement().getAttribute("ID");

                // Extract station name
                NodeList nList = doc.getElementsByTagName("Station");
                LinkedList<String> stationNames = new LinkedList<>();
                for (int temp = 0; temp < nList.getLength(); temp++) {
                    org.w3c.dom.Node nNode = nList.item(temp);

                    if (nNode.getNodeType() == org.w3c.dom.Node.ELEMENT_NODE) {
                        Element eElement = (Element) nNode;

                        // Check which format the English name is in and add it
                        if (eElement.getElementsByTagName("name_en").getLength() > 0) {
                            stationNames.add(eElement.getElementsByTagName("name_en").item(0).getTextContent());
                        } else if (eElement.getElementsByTagName("stopName_e").getLength() > 0) {
                            stationNames.add(eElement.getElementsByTagName("stopName_e").item(0).getTextContent());
                        }
                    }
                }
                this.busRoutePlanStationName.put(routeId, stationNames);

                // Match each station name to a Node
                LinkedList<Node> networkNodeList = new LinkedList<>();
                stationNames.forEach(name -> {
                    networkNodeList.add(this.busStationMap.get(name).getBusNode());
                });
                this.busRoutePlanStationNode.put(routeId, networkNodeList);
            }
        }
    }

    private void initializeBusDispatch() {
        // TODO: we are using 15min dispatch universally, since bus schedule is not complete. Modify later
        this.initialTimes = new HashMap<>();
        this.timeToNextBus = new HashMap<>();
        String fileName = System.getProperty("user.dir")
                + File.separator + config.getProperty("file.bus.busRouteIds");
        try (BufferedReader reader = new BufferedReader(new FileReader(fileName))) {
            String line;
            while ((line = reader.readLine()) != null) {
                // Remove commas and any unwanted whitespace
                String processedLine = line.trim().replace(",", "");

                // Use processed string as key in the map and initialize with 0 for this example
                this.initialTimes.put(processedLine, 15 * 60);
                this.timeToNextBus.put(processedLine, 15 * 60);
            }
        } catch (IOException e) {
            logger.error("Error reading txt file for loadig bus routes: " + e);
        }
    }

    /**
     * For each route
     */
    private void initializeShortestPaths() {
        // Create a Map<String, List<Nodes>> for each new bus, the String is station names except the first station
        // each key corresponds to the network nodes that will be experienced from current station to next station.
        this.routeShortestPathDatabase = new HashMap<>();

        this.busRoutePlanStationNode.forEach((routeId, networkNodes) -> {
            this.routeShortestPathDatabase.put(routeId, new HashMap<>());
            Map<String, LeastCostPathCalculator.Path> currentRoutePlan = this.routeShortestPathDatabase.get(routeId);
            for (int i = 0; i < networkNodes.size() - 1; i++) {
                LeastCostPathCalculator.Path path =
                        this.router.calcLeastCostPath(networkNodes.get(i), networkNodes.get(i + 1),
                                0, null, null);
//                if (path == null) {
//                    Coord coord1 = networkNodes.get(i).getCoord();
//                    Coord coord2 = networkNodes.get(i + 1).getCoord();
//                    System.out.println(networkNodes.get(i).getCoord());
//                    System.out.println(networkNodes.get(i + 1).getCoord());
//                    double deltaX = coord1.getX() - coord2.getX();
//                    double deltaY = coord1.getY() - coord2.getY();
//
//                    System.out.println("Distance: " + Math.sqrt(deltaX * deltaX + deltaY * deltaY));
//                }
                String fromTo = this.busRoutePlanStationName.get(routeId).get(i) + "->" +
                        this.busRoutePlanStationName.get(routeId).get(i + 1);
//                currentRoutePlan.put(this.busRoutePlanStationName.get(routeId).get(i + 1), path);
                currentRoutePlan.put(fromTo, path);
            }
        });
    }

    /**
     * Called regularly, checks every route for whether dispatch a new bus or keep waiting.
     *
     * @param runningBuses a map of
     * @return
     */
    public Map<String, ArrayDeque<Bus>> dispatchBus(Map<String, ArrayDeque<Bus>> runningBuses, int currentTime) {
        // TODO: assume dispatch use global headway schedule, dispatch buses by hourly headway schedule instead of route-wise
        this.timeToNextBus.forEach((route, time) -> {
            if (time <= 0) { // should dispatch a new bus for current route
                Bus newBus = createBus(route);
                runningBuses.get(route).add(newBus);
            }
        });
        // decrement timer and restore countdown
//        for (Map.Entry<String, Integer> entry : this.timeToNextBus.entrySet()) {
//            int updateTime = entry.getValue();
//            if (updateTime <= 0) {
//                entry.setValue(this.initialTimes.get(entry.getKey()));
//            } else {
//                updateTime -= this.deltaT;
//                entry.setValue(updateTime);
//            }
//        }
        for (Map.Entry<String, Integer> entry : this.timeToNextBus.entrySet()) {
            int updateTime = entry.getValue();
            if (updateTime <= 0) {
                // using hourly headway instead. Modulus by 24 to prevent 86400 causing trouble
                entry.setValue(busHeadways.get((currentTime / 3600) % 24));
            } else {
                updateTime -= this.deltaT;
                entry.setValue(updateTime);
            }
        }
        return runningBuses;
    }


    /**
     * Creates a new bus on the given route
     *
     * @param route
     * @return
     */
    public Bus createBus(String route) {
        // get a copy of station names on the route
        LinkedList<String> nameList = new LinkedList<>(this.busRoutePlanStationName.get(route));
        Bus bus = new Bus(nameList.get(0), nameList.get(nameList.size() - 1),
                nameList, this.routeShortestPathDatabase.get(route), route);
        // since second station should be kept at first element of this LinkedList for polling
        bus.setStartTime(this.currentTime);
        bus.setPassengerOnBoard(new HashMap<>());
        bus.setCurrentStation(bus.getOriginStation());
        bus.setNextStation(bus.getRoutePlanName().poll());
        bus.setSpeed(this.DEFAULT_SPEED);
        bus.setId(idCounter++);
        return bus;
    }

    public void timeUpdate() {
        this.currentTime += this.deltaT;
    }
}
