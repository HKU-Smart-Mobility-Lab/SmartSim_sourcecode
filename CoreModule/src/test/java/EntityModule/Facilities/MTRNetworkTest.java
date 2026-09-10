package EntityModule.Facilities;

import EntityModule.Demand.Passenger;
import EntityModule.Transportation.MTRTrain;
import RoutingModule.MTRTravelPlan;
import PricingModule.PricingService;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.*;

public class MTRNetworkTest {

    /**
     * helper function to print everything in trainRoutePlan for initializing new MTRTrain
     *
     * @param trainRoutePlan the route plan from any station to any station of MTR system
     */
    public static void printTrainRoutePlan(Map<LineCode, Map<StationCode, Map<StationCode, LinkedList<StationCode>>>> trainRoutePlan) {
        for (Map.Entry<LineCode, Map<StationCode, Map<StationCode, LinkedList<StationCode>>>> lineEntry : trainRoutePlan.entrySet()) {
            LineCode line = lineEntry.getKey();
            System.out.println("Line: " + line);

            for (Map.Entry<StationCode, Map<StationCode, LinkedList<StationCode>>> originEntry : lineEntry.getValue().entrySet()) {
                StationCode originStation = originEntry.getKey();
                System.out.println("  From Station: " + originStation);

                for (Map.Entry<StationCode, LinkedList<StationCode>> destinationEntry : originEntry.getValue().entrySet()) {
                    StationCode destinationStation = destinationEntry.getKey();
                    System.out.println("    To Station: " + destinationStation);

                    LinkedList<StationCode> route = destinationEntry.getValue();
                    System.out.print("      Route: ");

                    for (StationCode station : route) {
                        System.out.print(station + " ");
                    }

                    System.out.println(); // Newline for readability after each route
                }
            }
        }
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

    /**
     * Basic structure of test script is to run a for loop, simulating timelapse. The function call sequence is already
     * provided. To test more passengers, simply generate
     *
     * @param args
     */
    public static void main(String[] args) throws IOException {
        // Specify the file path where your network data is stored
        String inputFilePath = "CoreModule/src/main/resources/Graph/MTR_Service_Network.csv";
        String untraveledStationFilePath = "CoreModule/src/main/resources/Graph/mtr_stations_untraveled.json";
        String trainRoutePlanFilePath = "CoreModule/src/main/resources/Graph/mtr_line_routeplan.json";
        String adjacentETAFilePath = "CoreModule/src/main/resources/Graph/stationcode_distance_googlemap.json";
        String travelPlanDatabaseFilePath = "CoreModule/src/main/resources/Graph/mtr_travel_plan_database_least_" +
                "interchange.json";
        String root = System.getProperty("user.dir");
        String FileName = "config.properties";
        String filePath = root + File.separator + "CoreModule" + File.separator + "src" + File.separator + "main"
                + File.separator + "resources" + File.separator + FileName;
        BufferedReader bufferedReader = new BufferedReader(new FileReader(filePath));
        Properties props = new Properties();
        props.load(bufferedReader);
        Properties config = props;
        int deltaT = 5;

        // initialize the MTRNetwork with the file path
        MTRNetwork mtrNetwork = new MTRNetwork(config, new PricingService(config));

        // check mtr travel plan
        MTRTravelPlan passengerOneTravelPlan = mtrNetwork.getTravelPlanMaker().
                getTravelPlan(StationCode.HKU, StationCode.LOW);

        Passenger passengerOne = new Passenger(0, StationCode.HKU, StationCode.LOW, passengerOneTravelPlan);

        // test MTRNetwork with a Loop

        // 1. generate a sample passenger from Kennedy Town to Whampoa, this route allows us to test interchanges
        int passengerIdCounter = 1;

        // FIXME: some station pairs will stuck passengers in one of the interchange stations, such as SIH to TKO
        StationCode origin = StationCode.SIH;
        StationCode destination = StationCode.TKO;

//        StationCode origin = StationCode.values()[ThreadLocalRandom.current().nextInt(StationCode.values().length)];
//        StationCode destination;
//        do {
//            destination = StationCode.values()[ThreadLocalRandom.current().nextInt(StationCode.values().length)];
//        } while (origin == destination);


        MTRTravelPlan tempMTRTravelPlan = mtrNetwork.getTravelPlanMaker().
                getTravelPlan(origin, destination);
//        Passenger tempPassenger = new Passenger(passengerIdCounter++, origin, destination, tempMTRTravelPlan);
//        List<Passenger> newPassengersToMTR = new ArrayList<>();
//        newPassengersToMTR.add(tempPassenger);


        // Generate 1000 passengers, check their travel times
        origin = StationCode.HKU;
        destination = StationCode.LOW;
        tempMTRTravelPlan = mtrNetwork.getTravelPlanMaker().
                getTravelPlan(origin, destination);
        System.out.println(tempMTRTravelPlan.toString());
//        printTravelPlan(tempPassenger);

        int testPassengerNum = 100;
        List<Passenger> newPassengersToMTR = new ArrayList<>();
        Passenger passenger;
//        for (int i = 0; i < testPassengerNum; i++) {
//            passenger = new Passenger(i, origin, destination, tempMTRTravelPlan);
//            passenger.setEnterMTRTime(0);
//            newPassengersToMTR.add(passenger);
//
//        }

        // 2. run a for loop
        int totalTime = 0;
        int leaveCount = 0;
        int totalTrainSize = 0;
        int idCounter = 0;
        StationCode[] stationCodes = StationCode.values();
        Random random = new Random();
        int randomIndex1 = -1;
        int randomIndex2 = -1;

        // Time statistics
        long startTime = System.nanoTime();

        for (int i = 0; i < 86400; i += deltaT) {
            if (i > 3600 && i % 60 == 0) {
//                for (int j = 0; j < testPassengerNum; j++) {
//                    passenger = new Passenger(j, origin, destination, tempMTRTravelPlan);
//                    passenger.setEnterMTRTime(i);
//                    newPassengersToMTR.add(passenger);
//                }
                int nextCount = idCounter + 100;
                while (idCounter < nextCount) {
                    randomIndex1 = random.nextInt(stationCodes.length);
                    origin = stationCodes[randomIndex1];
                    do {
                        randomIndex2 = random.nextInt(stationCodes.length);

                    } while (randomIndex1 == randomIndex2);
                    destination = stationCodes[randomIndex2];
                    tempMTRTravelPlan = mtrNetwork.getTravelPlanMaker().
                            getTravelPlan(origin, destination);
                    passenger = new Passenger(idCounter, origin, destination, tempMTRTravelPlan);
                    passenger.setEnterMTRTime(i);
                    newPassengersToMTR.add(passenger);
                    idCounter++;
                }
            }
            // 1. Call passengerUpdate
//            List<Passenger> passengersLeavingMTR = mtrNetwork.passengerUpdate(newPassengersToMTR);
            List<Passenger> passengersLeavingMTR = mtrNetwork.mtrSimulateStep(newPassengersToMTR);

            newPassengersToMTR.clear();
            for (Passenger leavingPassenger : passengersLeavingMTR) {
                if (leavingPassenger.getPassengerId() == 1) {
                    System.out.println(leavingPassenger.getMtrTravelRecord().toString());
                }
                leavingPassenger.setLeaveMTRTime(mtrNetwork.getCurrentTime());
                totalTime += leavingPassenger.getLeaveMTRTime() - leavingPassenger.getEnterMTRTime();
            }
            leaveCount += passengersLeavingMTR.size();

//            // 2. Call trainUpdate
//            mtrNetwork.trainUpdate();
//            // 3. Call timeUpdate
//            mtrNetwork.timeUpdate();
            if (i % 1800 == 0) {
                for (Map<StationCode, ArrayDeque<MTRTrain>> line : mtrNetwork.getRunningTrains().values()) {
                    for (ArrayDeque<MTRTrain> deque : line.values()) {
                        totalTrainSize += deque.size();
                    }
                }
                System.out.println("Trains running in the network: " + totalTrainSize);
                totalTrainSize = 0;
            }

        }

        long endTime = System.nanoTime();

        long timeElapsed = (endTime - startTime) / 1_000_000;

        System.out.println("Time elapsed on simulation: " + timeElapsed + " ms");

        System.out.println(leaveCount + " Passenger leaving, Average time in MTR: " + totalTime / leaveCount);
        // TODO: use multiple passengers
    }

    public static void printTravelPlan(Passenger passenger) {

        System.out.println("Passenger traveling from " + passenger.getMtrOriginStation() +
                " to " + passenger.getMtrDestinationStation());
        System.out.print("Expected traveled stations: ");
        passenger.getPassengerMTRTravelPlan().getStationSequence().forEach(stationCode ->
                System.out.print(stationCode + "->"));
        System.out.println("Exiting");
        System.out.print("Expected interchange stations: ");
        passenger.getMtrInterchangeStationQueue().forEach(stationCode ->
                System.out.print(stationCode + " "));
        System.out.println();
    }
}
