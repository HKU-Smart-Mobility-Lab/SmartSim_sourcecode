package EntityModule.Transportation;

import EntityModule.Demand.Passenger;
import EntityModule.Facilities.LineCode;
import EntityModule.Facilities.MTRNetwork;
import EntityModule.Facilities.StationCode;
import RoutingModule.MTRTravelPlan;
import PricingModule.PricingService;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.*;

class MTRTrainTest {

    private int deltaT = 15;

    private static Properties config;

    private MTRNetwork mtrNetwork = new MTRNetwork(config, new PricingService(config));

    /**
     * tests if passengers can be unloaded to certain station, given multiple passengers bounding for different stations
     * on the current train.
     */
    @Test
    void unloadPassengers() {
        List<StationCode> islStationCodes = new ArrayList<>();
        islStationCodes.add(StationCode.HKU);
        islStationCodes.add(StationCode.SYP);
        islStationCodes.add(StationCode.SHW);
        islStationCodes.add(StationCode.ADM);
        islStationCodes.add(StationCode.WAC);

        LinkedList<StationCode> routePlan = new LinkedList<>();
        LineCode line = LineCode.ISL;
        StationCode origin = StationCode.KET;
        StationCode destination = StationCode.CHW;
        routePlan = this.mtrNetwork.getTrainFactory().getRoutePlan(LineCode.ISL, origin, destination);
        MTRTrain testTrain = this.mtrNetwork.getTrainFactory().createMTRTrain(0, line, origin, destination, routePlan);

        // create passengers that will get off at different stations, and test unload passenger in one station
        List<Passenger> testPassengers = new ArrayList<>();
        int idCounter = 0;
        MTRTravelPlan testPassengerTravelPlan;
        for (StationCode destStationCode : islStationCodes) {
            testPassengerTravelPlan = this.mtrNetwork.getTravelPlanMaker().getTravelPlan(origin, destStationCode);
            testPassengers.add(new Passenger(idCounter++, origin, destStationCode, testPassengerTravelPlan));
        }

        // load these passengers to the train
        testTrain.loadPassengers(testPassengers);

        Random randomInt = new Random();
        StationCode randomUnloadStation = islStationCodes.get(randomInt.nextInt(islStationCodes.size()));
        List<Passenger> unloadedPassengers = testTrain.unloadPassengers(randomUnloadStation);
        Assertions.assertNotNull(unloadedPassengers); // should not get null
        Assertions.assertEquals(1, unloadedPassengers.size()); // 1 passenger get off
        Assertions.assertEquals(4, testTrain.getPassengerOnBoardSize()); // 4 passengers left on train
    }

    /**
     * test if passengers can be correctly loaded to a train
     */
    @Test
    void loadPassengers() {
        List<StationCode> islStationCodes = new ArrayList<>();
        islStationCodes.add(StationCode.HKU);
        islStationCodes.add(StationCode.SYP);
        islStationCodes.add(StationCode.SHW);
        islStationCodes.add(StationCode.ADM);
        islStationCodes.add(StationCode.WAC);

        LinkedList<StationCode> routePlan = new LinkedList<>();
        LineCode line = LineCode.ISL;
        StationCode origin = StationCode.KET;
        StationCode destination = StationCode.CHW;
        routePlan = this.mtrNetwork.getTrainFactory().getRoutePlan(LineCode.ISL, origin, destination);
        MTRTrain testTrain = this.mtrNetwork.getTrainFactory().createMTRTrain(0, line, origin, destination, routePlan);

        // create passengers that will get off at different stations, and test unload passenger in one station
        List<Passenger> testPassengers = new ArrayList<>();
        int idCounter = 0;
        MTRTravelPlan testPassengerTravelPlan;
        for (StationCode destStationCode : islStationCodes) {
            testPassengerTravelPlan = this.mtrNetwork.getTravelPlanMaker().getTravelPlan(origin, destStationCode);
            testPassengers.add(new Passenger(idCounter++, origin, destStationCode, testPassengerTravelPlan));
        }

        // load these passengers to the train
        testTrain.loadPassengers(testPassengers);

        Assertions.assertEquals(5, testTrain.getPassengerOnBoardSize()); // expect 5
    }

}
