package EntityModule.Facilities;

import EntityModule.Demand.Passenger;
import MainFunction.Simulator;
import PricingModule.PricingService;
import RoutingModule.BusTravelPlan;
import static com.mongodb.client.model.Filters.eq;

import Utils.SimUtil;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.MongoCollection;
import com.opencsv.CSVReader;
import com.opencsv.CSVReaderBuilder;
import com.opencsv.exceptions.CsvException;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.bson.Document;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;


public class BusNetworkTest {
    private static final Logger LOGGER = LogManager.getLogger(BusNetworkTest.class);

    /**
     * the container for loading Zijian's processed bus passenger data
     */
    private static TreeMap<Integer, List<Passenger>> passengerMap = new TreeMap<>();

    public static BusTravelPlan getBusTravelPlans(String fromTo){
        // Connect to the MongoDB server
        try (MongoClient client = MongoClients.create("mongodb://localhost:27016")) {
            System.out.println("connected");
            // Access the database and collection
            MongoDatabase database = client.getDatabase("bus_least_interchange");
            MongoCollection<Document> collection = database.getCollection("plan");
            System.out.println("got collection");

            System.out.println("Collection Name: " + collection.getNamespace().getCollectionName());

            // Print database name
            System.out.println("Database Name: " + collection.getNamespace().getDatabaseName());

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
            // FIXME: logger will consume too much memory, just ignore first
//            LOGGER.error("Error while loading bus travel plan: " + e);
        }
        return null;
    }

    public static Properties loadConfig() throws IOException {
        String root = System.getProperty("user.dir");
        String FileName = "config.properties";
        String filePath = root + File.separator + "CoreModule" + File.separator + "src" + File.separator + "main"
                + File.separator + "resources" + File.separator + FileName;
        BufferedReader bufferedReader = new BufferedReader(new FileReader(filePath));
        Properties props = new Properties();
        props.load(bufferedReader);
        return props;
    }

    public static void readBusPassengerCSVData() throws IOException{

        String csvFile = "CoreModule/src/main/resources/Demand/bus_passenger_sampled.csv";
        System.out.println("Start loading bus_passengers.csv");
        int idCounter = 0;
        int failedTravelPlanCounter = 0;
        try (CSVReader reader = new CSVReaderBuilder(new FileReader(csvFile)).withSkipLines(1).build()) {
            DateTimeFormatter timeFormatter = DateTimeFormatter.ofPattern("H:mm:ss");
            List<String[]> records = reader.readAll();
            int lineCounter = 0;
            for (String[] record : records) {
                String timeString = record[0];
                LocalTime time = LocalTime.parse(timeString, timeFormatter);
                int timeInSeconds = time.toSecondOfDay();
                String from = record[record.length - 2];
                String to = record[record.length - 1];
                BusTravelPlan tempTravelPlan = SimUtil.getBusTravelPlans(from, to);
                if (tempTravelPlan != null){
                    Passenger passenger = new Passenger(idCounter++, from, to, tempTravelPlan);
                    passenger.setEnterBusTime(timeInSeconds);
                    passengerMap.computeIfAbsent(Integer.valueOf(timeInSeconds), k -> new ArrayList<>()).add(passenger);
                } else {
                    failedTravelPlanCounter++;
//                    System.out.println(timeInSeconds + " " + from + "-->" + to);
                }
                lineCounter++;
                if (lineCounter % 50000 == 0) {
                    System.out.println(lineCounter);
                }
            }
        } catch (IOException | CsvException e) {
            e.printStackTrace();
        }
        System.out.println("Finished loading bus_passengers.csv data");
        System.out.println(idCounter);
        System.out.println(failedTravelPlanCounter);
    }

    public static List<Passenger> getPassengersForInterval(Integer startTime, Integer endTime) {
        List<Passenger> passengersForInterval = new ArrayList<>();

        // Submap is inclusive of the start time and exclusive of the end time
        SortedMap<Integer, List<Passenger>> subMap = passengerMap.subMap(startTime, endTime);

        for (List<Passenger> passengerList : subMap.values()) {
            passengersForInterval.addAll(passengerList);
        }

        return passengersForInterval;
    }

    public static void main(String[] args) throws IOException{

//        readBusPassengerCSVData();

        int deltaT = 5;
        int speedUpdateInterval = 300;
        Properties config = loadConfig();
        Simulator simulator = new Simulator(config, new PricingService(config));
        simulator.reset();

        // Initialize BusNetwork
        BusNetwork busNetwork = new BusNetwork(config, simulator.networkV2, new PricingService(config));

//        // Initialize a bus travel plan
//        BusTravelPlan passengerOneTravelPlan = getBusTravelPlans("Austin Road West-->St. Clare's Girls' School, Mount Davis Road");
//        System.out.println(passengerOneTravelPlan);
//        Passenger passengerOne = new Passenger(0, "Austin Road West", "St. Clare's Girls' School, Mount Davis Road", passengerOneTravelPlan);

        String origin = "Austin Road West";
        String destination = "St. Clare's Girls' School, Mount Davis Road";
        //TODO: wrap up this getBusTravelPlan
        BusTravelPlan tempBusTravelPlan = SimUtil.getBusTravelPlans(origin, destination);
        System.out.println(tempBusTravelPlan);
        int testPassengerNum = 100;
        List<Passenger> newPassengersToBus = new ArrayList<>();
        Passenger passenger;
//        for (int i = 0; i < testPassengerNum; i++) {
//            passenger = new Passenger(i, origin, destination, tempBusTravelPlan);
//            passenger.setEnterBusTime(0);
//            newPassengersToBus.add(passenger);
//
//        }

        int leaveCount = 0;
        int totalCount = 0;
        int totalTime = 0;
        int idCounter = 0;
        Random random = new Random();

        busNetwork.speedUpdate();

        List<String> stationNameList = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new FileReader(System.getProperty("user.dir")
                + File.separator + config.getProperty("file.bus.busStationNames")))) {
            String line;
            while ((line = reader.readLine()) != null) {
                stationNameList.add(line);
            }
        } catch (IOException e) {
            e.printStackTrace();
        }

        long totalTimeSimulationStep = 0;
        long totalTimeTravelPlanLookup = 0;
        long totalTimeIO = 0;
        for (int i = 0; i < 86400; i += Integer.parseInt(config.getProperty("simulation.deltaT"))) {
            // Generate passengers with random OD pairs
//            if (i % 60 == 0) {
//                long startTime, endTime;
//                int nextCount = idCounter + 100;
//                startTime = System.nanoTime();
//                while (idCounter < nextCount) {
//                    int firstIndex = random.nextInt(stationNameList.size());
//                    int secondIndex;
//                    do {
//                        secondIndex = random.nextInt(stationNameList.size());
//                    } while (secondIndex == firstIndex);
//                    String from = stationNameList.get(firstIndex);
//                    String to = stationNameList.get(secondIndex);
//                    BusTravelPlan tempTravelPlan = SimUtil.getBusTravelPlans(from, to);
//                    if (tempTravelPlan == null) {
//                        idCounter++;
//                        continue;
//                    }
//                    passenger = new Passenger(idCounter, from, to, tempTravelPlan);
//                    passenger.setEnterBusTime(i);
//                    newPassengersToBus.add(passenger);
//                    idCounter++;
//                }
//                endTime = System.nanoTime();
//                totalTimeTravelPlanLookup += (endTime - startTime);
//            }

//            newPassengersToBus.addAll(getPassengersForInterval(Integer.valueOf(i), Integer.valueOf(i + deltaT)));
            long IOStartTime = System.nanoTime();
            newPassengersToBus.addAll(SimUtil.BusPassenger(i, i + deltaT));
            long IOEndTime = System.nanoTime();
            totalTimeIO += IOEndTime - IOStartTime;
            long startTime = System.nanoTime();
            // 1. Call passengerUpdate
            List<Passenger> passengersLeavingBus = busNetwork.busSimulateStep(newPassengersToBus);
            long endTime = System.nanoTime();
            totalTimeSimulationStep += (endTime - startTime);
            newPassengersToBus.clear();
            for (Passenger leavingPassenger : passengersLeavingBus) {
                leavingPassenger.setLeaveBusTime(busNetwork.getCurrentTime());
                totalTime += leavingPassenger.getLeaveBusTime() - leavingPassenger.getEnterBusTime();
            }
            leaveCount += passengersLeavingBus.size();

            busNetwork.writeBusStatusToCsv();

            System.out.print("\rProgress: " + (i + 1) * 100 / 86400 + "%");
        }
        System.out.println("Total time spent on simulation: " + (totalTimeSimulationStep / 1e9) + " seconds");
//        System.out.println("Total time spent on routePlan lookup: " + (totalTimeTravelPlanLookup / 1e9) + " seconds");
        System.out.println("Total time spend on busPassenger IO: " + (totalTimeIO / 1e9) + " seconds");
//        System.out.println("Inserted " + totalCount + "passengers to bus network.");
        System.out.println(leaveCount + " Passenger leaving.");
        System.out.println("Average time in bus network: " + totalTime / leaveCount);
    }
}
