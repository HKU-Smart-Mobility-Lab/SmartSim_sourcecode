package EntityModule.Facilities;

import EntityModule.Demand.Passenger;
import EntityModule.Transportation.MTRTrain;
import RoutingModule.MTRTravelPlan;
import PricingModule.PricingService;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

class MTRStationTest {
    private String inputFilePath =
            "CoreModule/src/main/resources/Graph/MTR_Service_Network.csv";
    private String untraveledStationFilePath =
            "CoreModule/src/main/resources/Graph/mtr_stations_untraveled.json";
    private String trainRoutePlanFilePath =
            "CoreModule/src/main/resources/Graph/mtr_line_routeplan.json";
    private String adjacentETAFilePath =
            "CoreModule/src/main/resources/Graph/stationcode_distance_googlemap.json";
    private String travelPlanDatabaseFilePath =
            "CoreModule/src/main/resources/Graph/mtr_travel_plan_database_NO_WALK.json";

    private static Properties config;

    private MTRNetwork mtrNetwork = new MTRNetwork(config, new PricingService(config));

    /**
     * test if passengers in a station can be correctly picked up by a correct train
     */
    @Test
    void testBoardPassengers() {
        LinkedList<StationCode> routePlan = new LinkedList<>();
        routePlan = this.mtrNetwork.getTrainFactory().getRoutePlan(LineCode.ISL,
                StationCode.KET,
                StationCode.CHW);
        // Create a test train on Island line
        MTRTrain testTrain = this.mtrNetwork.getTrainFactory().createMTRTrain(
                0,
                LineCode.ISL,
                StationCode.KET,
                StationCode.CHW,
                routePlan
        );
        // insert a passenger at one station, and send a train that is available for boarding to pick up the passenger
        StationCode origin = StationCode.KET;
        StationCode destination;
        do {
            destination = StationCode.values()[ThreadLocalRandom.current().nextInt(StationCode.values().length)];
        } while (origin == destination);
        MTRTravelPlan testPassengerTravelPlan = this.mtrNetwork.getTravelPlanMaker().getTravelPlan(origin, destination);
        Passenger testPassenger = new Passenger(0, origin, destination, testPassengerTravelPlan);
        List<Passenger> testPassengerList = new ArrayList<>();
        testPassengerList.add(testPassenger);

        // Notice that in normal enter station process, the first station for passenger to enter is get from its
        // enterStationQueue, so we manually poll the queue once
        MTRStation testStation = this.mtrNetwork.getMtrStations().get(testPassenger.getMtrEnterStationQueue().poll());
        testStation.enterStation(testPassengerList, 0);

        // make the empty train available for boarding, test if train can unload the passenger
        testTrain.updateBoardingStatus(true, this.mtrNetwork.getMtrStations(), 0);
        testStation.boardPassengers(testTrain, 0);

        // if there are any passengers left on the platform, the test fails
        boolean allEmpty = false;
        for (Queue<Passenger> queue : testStation.getPlatformQueues().values()) {
            if (!queue.isEmpty()) {
                allEmpty = true;
            }
        }
        Assertions.assertFalse(allEmpty); // expect allEmpty to keep false
    }

    /**
     * test if passengers can enter a station correctly
     */
    @Test
    void testEnterStation() {
        // generate a random travel, and insert the passenger to the network
        StationCode origin = StationCode.values()[ThreadLocalRandom.current().nextInt(StationCode.values().length)];
        StationCode destination;
        do {
            destination = StationCode.values()[ThreadLocalRandom.current().nextInt(StationCode.values().length)];
        } while (origin == destination);

        MTRTravelPlan testPassengerTravelPlan = this.mtrNetwork.getTravelPlanMaker().getTravelPlan(origin, destination);
        Passenger testPassenger = new Passenger(0, origin, destination, testPassengerTravelPlan);
        List<Passenger> testPassengerList = new ArrayList<>();
        testPassengerList.add(testPassenger);


        // if there is interchange involved, we check the second station in the enterStationQueue, otherwise use dest
        StationCode nextGetoffStationDirection = null;
        MTRStation originStation = this.mtrNetwork.getMtrStations().get(testPassenger.getMtrEnterStationQueue().poll());
        if (testPassenger.getMtrEnterStationQueue().size() >= 1) { // interchange involved
            Queue<StationCode> enterStationQueueCopy = new ArrayDeque<>(testPassenger.getMtrEnterStationQueue());
            nextGetoffStationDirection = enterStationQueueCopy.poll(); // get the first interchange station
            // use the first interchange station to figure out the direction of platform queue he/she entered
            for (Map.Entry<StationCode, List<StationCode>> entry : originStation.getRouteMap().entrySet()) {
                List<StationCode> stationList = entry.getValue();
                if (stationList.contains(nextGetoffStationDirection)) {
                    // Get the terminal station code in the list
                    nextGetoffStationDirection = stationList.get(stationList.size() - 1);
                    break;
                }
            }
        } else { // no interchange involved, simply use the destination to find direction
            for (Map.Entry<StationCode, List<StationCode>> entry : originStation.getRouteMap().entrySet()) {
                List<StationCode> stationList = entry.getValue();
                if (stationList.contains(destination)) {
                    // Get the terminal station code in the list
                    nextGetoffStationDirection = stationList.get(stationList.size() - 1);
                    break;
                }
            }
        }

        // System.out.println(String.format("origin %s, destination %s", origin, destination));
        // since enter station requires polling from enterStationQueue first, need to call enter after selecting direction
        this.mtrNetwork.getMtrStations().get(origin).enterStation(testPassengerList, 0);

        Assertions.assertNotNull(this.mtrNetwork.getMtrStations().get(origin).getPlatformQueues().get((nextGetoffStationDirection)));
        Assertions.assertEquals(testPassenger,
                this.mtrNetwork.getMtrStations().get(origin).getPlatformQueues().get(nextGetoffStationDirection).peek());
    }

    /**
     * simply testing if passengers at a station's exit list can be cleared
     */
    @Test
    void testLeaveStation() {
        // generate a random travel, and insert the passenger to the network
        StationCode origin = StationCode.values()[ThreadLocalRandom.current().nextInt(StationCode.values().length)];
        StationCode destination;
        do {
            destination = StationCode.values()[ThreadLocalRandom.current().nextInt(StationCode.values().length)];
        } while (origin == destination);
        MTRTravelPlan testPassengerTravelPlan = this.mtrNetwork.getTravelPlanMaker().getTravelPlan(origin, destination);
        Passenger testPassenger = new Passenger(0, origin, destination, testPassengerTravelPlan);

        this.mtrNetwork.getMtrStations().get(destination).getExitingPassengers().add(testPassenger);
        List<Passenger> exitingPassengers = (List<Passenger>) this.mtrNetwork.getMtrStations().get(destination).leaveStation();
        Assertions.assertNotNull(exitingPassengers);
        Assertions.assertEquals(exitingPassengers.get(0), testPassenger);
    }
}
