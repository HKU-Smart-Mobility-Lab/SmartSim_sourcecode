package EntityModule.Transportation;

import EntityModule.Facilities.MinibusStation;
import MainFunction.Simulator;
import OSMModule.NetworkV2;
import lombok.Getter;
import lombok.Setter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.*;

import org.matsim.api.core.v01.network.Node;
import org.matsim.core.router.DijkstraFactory;
import org.matsim.core.router.costcalculators.OnlyTimeDependentTravelDisutility;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;
import org.matsim.core.trafficmonitoring.FreeSpeedTravelTime;
import org.w3c.dom.*;

import javax.xml.parsers.*;

@Setter
@Getter
public class MinibusFactory {

    private static final Logger logger = LogManager.getLogger(MinibusFactory.class);

    private int deltaT;

    private Map<String, Integer> timeToNextMinibus;

    private LeastCostPathCalculator router;

    /**
     * Schedule of bus dispatch. Assume 15min dispatch at first
     */
    private Map<String, Integer> initialTimes;

    private Map<String, LinkedList<Node>> minibusRoutePlanStationNode;

    private Map<String, LinkedList<String>> minibusRoutePlanStationName;

    private Properties config;

    /**
     * top layer key is Route ID, next layer is all of each route's station names except origin
     * using the routePlanStationName to find the correct sequence and query the path that should be used next for bus
     */
    private Map<String, Map<String, LeastCostPathCalculator.Path>> routeShortestPathDatabase;

    /**
     * Same as the busStationMap in BusNetwork, used for creating new bus.
     */
    public Map<String, MinibusStation> minibusStationMap;

    private final int DEFAULT_SPEED = 18;

    private static int idCounter = 0;

    public MinibusFactory (Properties config, Map<String, MinibusStation> stationMap, NetworkV2 networkV2) {
        this.config = config;
        this.deltaT = Integer.parseInt(this.config.getProperty("simulation.deltaT"));
        this.minibusStationMap = stationMap;
        TravelTime travelTime = new FreeSpeedTravelTime();
        TravelDisutility travelDisutility = new OnlyTimeDependentTravelDisutility(travelTime);
        this.router = new DijkstraFactory().createPathCalculator(networkV2.network, travelDisutility, travelTime);
        this.minibusRoutePlanStationName = new HashMap<>();
        this.minibusRoutePlanStationNode = new HashMap<>();
        try {
            readRoutePlan();
        } catch (Exception e) {
            logger.error("Error reading bus route xml file: ", e);
        }
        initializeMinibusDispatch();
        initializeShortestPaths();
    }

    private void readRoutePlan() throws Exception {
        // TODO: switch to minibus related files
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
                this.minibusRoutePlanStationName.put(routeId, stationNames);

                // Match each station name to a Node
                LinkedList<Node> networkNodeList = new LinkedList<>();
                stationNames.forEach(name -> {
                    networkNodeList.add(this.minibusStationMap.get(name).getMinibusNode());
                });
                this.minibusRoutePlanStationNode.put(routeId, networkNodeList);
            }
        }
    }

    private void initializeMinibusDispatch() {
        // TODO: we are using 15min dispatch universally, since bus schedule is not complete. Modify later
        this.initialTimes = new HashMap<>();
        this.timeToNextMinibus = new HashMap<>();
        String fileName = System.getProperty("user.dir")
                + File.separator + config.getProperty("file.bus.busRouteIds");
        try (BufferedReader reader = new BufferedReader(new FileReader(fileName))) {
            String line;
            while ((line = reader.readLine()) != null) {
                // Remove commas and any unwanted whitespace
                String processedLine = line.trim().replace(",", "");

                // Use processed string as key in the map and initialize with 0 for this example
                this.initialTimes.put(processedLine, 15 * 60);
                this.timeToNextMinibus.put(processedLine, 15 * 60);
            }
        } catch (IOException e) {
            logger.error("Error reading txt file for loadig bus routes: " + e);
        }
    }

    /**
     * For each route
     */
    private void initializeShortestPaths(){
        // Create a Map<String, List<Nodes>> for each new bus, the String is station names except the first station
        // each key corresponds to the network nodes that will be experienced from current station to next station.
        this.routeShortestPathDatabase = new HashMap<>();

        this.minibusRoutePlanStationNode.forEach((routeId, networkNodes) -> {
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
                String fromTo = this.minibusRoutePlanStationName.get(routeId).get(i) + "->" +
                        this.minibusRoutePlanStationName.get(routeId).get(i + 1);
//                currentRoutePlan.put(this.busRoutePlanStationName.get(routeId).get(i + 1), path);
                currentRoutePlan.put(fromTo, path);
            }
        });
    }

    /**
     * Called regularly, checks every route for whether dispatch a new bus or keep waiting.
     * @param runningBuses a map of
     * @return
     */
    public Map<String, ArrayDeque<Minibus>> dispatchMinibus(Map<String, ArrayDeque<Minibus>> runningBuses) {
        this.timeToNextMinibus.forEach((route, time) -> {
            if (time <= 0) { // should dispatch a new bus for current route
                Minibus newBus = createMinibus(route);
                runningBuses.get(route).add(newBus);
            }
        });
        // decrement timer and restore countdown
        for (Map.Entry<String, Integer> entry : this.timeToNextMinibus.entrySet()) {
            int currentTime = entry.getValue();
            if (currentTime <= 0) {
                entry.setValue(this.initialTimes.get(entry.getKey()));
            } else {
                currentTime -= this.deltaT;
                entry.setValue(currentTime);
            }
        }
        return runningBuses;
    }

    /**
     * Creates a new bus on the given route
     * @param route
     * @return
     */
    public Minibus createMinibus(String route) {
        // get a copy of station names on the route
        LinkedList<String> nameList = new LinkedList<>(this.minibusRoutePlanStationName.get(route));
        Minibus minibus = new Minibus(nameList.get(0), nameList.get(nameList.size() - 1),
                nameList, this.routeShortestPathDatabase.get(route), route);
        // since second station should be kept at first element of this LinkedList for polling
        minibus.setPassengerOnBoard(new HashMap<>());
        minibus.setCurrentStation(minibus.getOriginStation());
        minibus.setNextStation(minibus.getRoutePlanName().poll());
        minibus.setSpeed(this.DEFAULT_SPEED);
        minibus.setId(idCounter++);
        return minibus;
    }
}