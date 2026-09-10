package ServiceModule;

import EntityModule.Demand.Passenger;
import EntityModule.Transportation.Car;
import EntityModule.Transportation.VehicleStatus;
import MainFunction.Simulator;
import OSMModule.NetworkV2;
import PricingModule.PricingService;
import Utils.TaxiKpiRecorder;
import Utils.VehicleMovement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaxiCarServiceTest {

    private static final double EPSILON = 1.0e-9;

    private Simulator simulator;

    @AfterEach
    void shutDownSimulatorExecutors() {
        if (simulator != null) {
            simulator.shutdownSimulatorThreadPools();
        }
    }

    @Test
    void matchingPartwayThroughCruisingLinkPreservesRemainingTraversal() {
        Network network = NetworkUtils.createNetwork();
        Node n0 = addNode(network, "n0", 0.0);
        Node n1 = addNode(network, "n1", 100.0);
        Node n2 = addNode(network, "n2", 200.0);
        Node n3 = addNode(network, "n3", 300.0);
        Link activeCruisingLink = addLink(network, "l01", n0, n1, 100.0, 10.0);
        Link pickupContinuation = addLink(network, "l12", n1, n2, 100.0, 10.0);
        Link deliveryLink = addLink(network, "l23", n2, n3, 100.0, 10.0);
        addLink(network, "l02-shortcut", n0, n2, 50.0, 10.0);

        NetworkV2 networkV2 = new NetworkV2();
        networkV2.network = network;
        TaxiCarService.networkV2 = networkV2;

        Properties config = new Properties();
        config.setProperty("pricing.storeIndividualPrices", "false");
        PricingService pricingService = new PricingService(config);
        simulator = new Simulator(config, pricingService);
        simulator.setCurrentTime(100);

        Car car = new Car();
        car.setId(1);
        // The speed has changed since this link was entered. Remaining time is
        // deliberately greater than length/currentSpeed, proving that explicit
        // progress state—not a fragile travel-time comparison—preserves it.
        car.setSpeed(40.0);
        car.setVehicleStatus(VehicleStatus.CRUISING);
        car.setCurrentNode(n0);
        car.setCurrentLink(activeCruisingLink);
        car.setLng(40.0);
        car.setLat(0.0);
        car.setItineraryNodeIdList(Arrays.asList(n0, n1));
        car.setItineraryLinkList(Collections.singletonList(activeCruisingLink));
        car.setStatusList(Collections.singletonList(VehicleStatus.CRUISING));
        car.setNextNodeIndex(1);
        car.setTimeToNextNode(4.0); // six seconds of this ten-second link are already complete
        car.setCurrentLinkProgressed(true);

        Passenger passenger = new Passenger();
        passenger.setOrderId(42);
        passenger.setStartTime(90);
        passenger.setOriginLng(n2.getCoord().getX());
        passenger.setOriginLat(n2.getCoord().getY());
        passenger.setDestLng(n3.getCoord().getX());
        passenger.setDestLat(n3.getCoord().getY());

        TaxiCarService service = new TaxiCarService(pricingService);
        List<Integer> failedMatches = new ArrayList<>();
        int result = service.carStatusUpdate(
                simulator, new ArrayList<>(), failedMatches, passenger, car);

        assertEquals(0, result);
        assertTrue(failedMatches.isEmpty());
        assertEquals(Arrays.asList(activeCruisingLink, pickupContinuation, deliveryLink),
                car.getItineraryLinkList());
        assertEquals(Arrays.asList(n0, n1, n2, n3), car.getItineraryNodeIdList());
        assertEquals(Arrays.asList(
                VehicleStatus.PICKUP, VehicleStatus.PICKUP, VehicleStatus.DELIVERY),
                car.getStatusList());
        assertSame(activeCruisingLink, car.getCurrentLink());
        assertSame(n0, car.getCurrentNode());
        assertEquals(40.0, car.getLng(), EPSILON); // no spatial reset to a node
        assertEquals(4.0, car.getTimeToNextNode(), EPSILON);
        assertEquals(24.0, car.getRemainingTime(), EPSILON);
        assertEquals(0, passenger.getGotPickupTime()); // pickup is not immediate

        VehicleMovement.StepResult firstStep = VehicleMovement.advance(
                car.getItineraryLinkList(), car.getNextNodeIndex(), car.getTimeToNextNode(),
                car.getSpeed(), 100.0, 5.0);
        assertEquals(1, firstStep.getCrossings().size());
        assertSame(activeCruisingLink, firstStep.getCrossings().get(0).getLink());
        assertEquals(104.0, firstStep.getCrossings().get(0).getEventTimeSeconds(), EPSILON);

        VehicleMovement.StepResult secondStep = VehicleMovement.advance(
                car.getItineraryLinkList(), firstStep.getState(), car.getSpeed(), 105.0, 1.5);
        assertEquals(1, secondStep.getCrossings().size());
        assertSame(pickupContinuation, secondStep.getCrossings().get(0).getLink());
        assertEquals(106.5, secondStep.getCrossings().get(0).getEventTimeSeconds(), EPSILON);
        assertFalse(secondStep.isComplete());

        TaxiKpiRecorder recorder = new TaxiKpiRecorder();
        recorder.recordArrival(passenger);
        recorder.recordMatched(passenger, simulator.getCurrentTime());
        recorder.recordPickedUp(passenger,
                secondStep.getCrossings().get(0).getEventTimeSeconds());
        assertEquals(16.5,
                recorder.snapshot().getPickedUpRequestToPickupWaitMeanSeconds(), EPSILON);
    }

    @Test
    void newlyAssignedUnprogressedCruisingLinkCanBeReplaced() {
        Network network = NetworkUtils.createNetwork();
        Node n0 = addNode(network, "n0", 0.0);
        Node n1 = addNode(network, "n1", 100.0);
        Node n2 = addNode(network, "n2", 200.0);
        Node n3 = addNode(network, "n3", 300.0);
        Link unstartedCruisingLink = addLink(network, "l01", n0, n1, 100.0, 10.0);
        addLink(network, "l12", n1, n2, 100.0, 10.0);
        Link directPickup = addLink(network, "l02-shortcut", n0, n2, 50.0, 10.0);
        Link deliveryLink = addLink(network, "l23", n2, n3, 100.0, 10.0);

        NetworkV2 networkV2 = new NetworkV2();
        networkV2.network = network;
        TaxiCarService.networkV2 = networkV2;

        Properties config = new Properties();
        config.setProperty("pricing.storeIndividualPrices", "false");
        PricingService pricingService = new PricingService(config);
        simulator = new Simulator(config, pricingService);
        simulator.setCurrentTime(100);

        Car car = new Car();
        car.setId(1);
        car.setSpeed(10.0);
        car.setVehicleStatus(VehicleStatus.CRUISING);
        car.setCurrentNode(n0);
        car.setCurrentLink(unstartedCruisingLink);
        car.setLng(n0.getCoord().getX());
        car.setLat(n0.getCoord().getY());
        car.setItineraryNodeIdList(Arrays.asList(n0, n1));
        car.setItineraryLinkList(Collections.singletonList(unstartedCruisingLink));
        car.setStatusList(Collections.singletonList(VehicleStatus.CRUISING));
        car.setNextNodeIndex(1);
        car.setTimeToNextNode(10.0);
        car.setCurrentLinkProgressed(false); // cruisingStep assigned it, but movement has not run

        Passenger passenger = new Passenger();
        passenger.setOrderId(43);
        passenger.setStartTime(90);
        passenger.setOriginLng(n2.getCoord().getX());
        passenger.setOriginLat(n2.getCoord().getY());
        passenger.setDestLng(n3.getCoord().getX());
        passenger.setDestLat(n3.getCoord().getY());

        TaxiCarService service = new TaxiCarService(pricingService);
        List<Integer> failedMatches = new ArrayList<>();
        int result = service.carStatusUpdate(
                simulator, new ArrayList<>(), failedMatches, passenger, car);

        assertEquals(0, result);
        assertTrue(failedMatches.isEmpty());
        assertEquals(Arrays.asList(directPickup, deliveryLink), car.getItineraryLinkList());
        assertEquals(Arrays.asList(n0, n2, n3), car.getItineraryNodeIdList());
        assertFalse(car.getItineraryLinkList().contains(unstartedCruisingLink));
        assertSame(directPickup, car.getCurrentLink());
        assertEquals(5.0, car.getTimeToNextNode(), EPSILON);
        assertFalse(car.isCurrentLinkProgressed());
    }

    private static Node addNode(Network network, String id, double x) {
        Node node = network.getFactory().createNode(
                Id.createNodeId(id), new Coord(x, 0.0));
        network.addNode(node);
        return node;
    }

    private static Link addLink(Network network, String id, Node from, Node to,
                                double length, double freeSpeed) {
        Link link = network.getFactory().createLink(Id.createLinkId(id), from, to);
        link.setLength(length);
        link.setFreespeed(freeSpeed);
        link.setCapacity(1000.0);
        link.setNumberOfLanes(1.0);
        network.addLink(link);
        return link;
    }
}
