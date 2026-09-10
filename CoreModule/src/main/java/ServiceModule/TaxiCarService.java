package ServiceModule;

import EntityModule.Demand.Passenger;
import EntityModule.Transportation.Car;
import EntityModule.Transportation.VehicleStatus;
import MainFunction.Simulator;
import OSMModule.NetworkV2;
import PricingModule.PricingService;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;
import router.costcalculators.OnlyTimeDependentTravelDisutility;
import router.speedy.SpeedyDijkstraFactory;
import router.util.LeastCostPathCalculator;
import router.util.TravelDisutility;
import router.util.TravelTime;
import trafficmonitoring.FreeSpeedTravelTime;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2024/1/27 12:42
 */
public class TaxiCarService implements ITransStatusUpdate{

    public static NetworkV2 networkV2;

    public PricingService pricingService;

    public TaxiCarService(PricingService pricingService) {
        this.pricingService = pricingService;
    }

    public int carStatusUpdate(Simulator simulator, List<List<Integer>> res, List<Integer> failMatch, int matchedPassengerId, int carId) {
        return carStatusUpdate(simulator, res, failMatch,
                simulator.achieveNoMatchedPassengers().get(matchedPassengerId),
                simulator.achieveNoMatchedCarMap().get(carId));
    }

    /** Uses step-level entity snapshots so full-fleet matching does not rebuild maps per order. */
    public int carStatusUpdate(Simulator simulator, List<List<Integer>> res,
                               List<Integer> failMatch, Passenger passenger, Car car) {
        int matchedPassengerId = passenger == null ? Integer.MIN_VALUE : passenger.getOrderId();
        try {
            if (passenger == null || car == null) {
                if (passenger != null) {
                    failMatch.add(matchedPassengerId);
                }
                return 1;
            }
            Coord passengerCoord = new Coord(passenger.getOriginLng(), passenger.getOriginLat());
            Coord desCoord = new Coord(passenger.getDestLng(), passenger.getDestLat());
            Coord carCoord = new Coord(car.getLng(), car.getLat());
            double speed = car.getSpeed() > 0 ? car.getSpeed() : Simulator.DEFAULT_SPEED;
            // A cruising taxi can be matched between two nodes. Its coordinates/currentNode
            // still refer to the last reached node, while timeToNextNode represents progress
            // already made on currentLink. Route from that link's to-node and retain the
            // unfinished link as a PICKUP prefix; otherwise replacing the itinerary would
            // teleport the taxi back to a node and lose a link-flow crossing.
            Link activeCruisingLink = null;
            double activeCruisingLinkRemainingTime = 0.0;
            if (car.getVehicleStatus() == VehicleStatus.CRUISING
                    && car.getCurrentLink() != null
                    && car.getTimeToNextNode() > 0.0
                    && car.isCurrentLinkProgressed()) {
                activeCruisingLink = car.getCurrentLink();
                activeCruisingLinkRemainingTime = car.getTimeToNextNode();
            }
            Node startNode = activeCruisingLink == null
                    ? NetworkUtils.getNearestNode(networkV2.network, carCoord)
                    : activeCruisingLink.getToNode();
            Node passengerNode = NetworkUtils.getNearestNode(networkV2.network, passengerCoord);
            Node desNode = NetworkUtils.getNearestNode(networkV2.network, desCoord);
            TravelTime travelTime = new FreeSpeedTravelTime();
            TravelDisutility travelDisutility = new OnlyTimeDependentTravelDisutility(travelTime);
            SpeedyDijkstraFactory speedyDijkstraFactory = new SpeedyDijkstraFactory();
            LeastCostPathCalculator router = speedyDijkstraFactory.createPathCalculator(networkV2.network, travelDisutility, travelTime);
            LeastCostPathCalculator.Path pickupPath =
                    router.calcLeastCostPath(startNode, passengerNode, 0, null, null);
            LeastCostPathCalculator.Path deliveryPath =
                    router.calcLeastCostPath(passengerNode, desNode, 0, null, null);
            if (pickupPath == null || deliveryPath == null || pickupPath.nodes.isEmpty()
                    || deliveryPath.nodes.isEmpty()) {
                failMatch.add(matchedPassengerId);
                return 1;
            }
            double pickupTravelTime = activeCruisingLinkRemainingTime + pickupPath.travelTime;
            if (pickupTravelTime > 5000) {
                failMatch.add(matchedPassengerId);
                return 1;
            }

            List<Node> itineraryNodeList = new ArrayList<>();
            List<Link> itineraryLinkList = new ArrayList<>();
            if (activeCruisingLink != null) {
                itineraryNodeList.add(activeCruisingLink.getFromNode());
                itineraryNodeList.add(activeCruisingLink.getToNode());
                itineraryLinkList.add(activeCruisingLink);
                if (pickupPath.nodes.size() > 1) {
                    itineraryNodeList.addAll(pickupPath.nodes.subList(1, pickupPath.nodes.size()));
                }
            } else {
                itineraryNodeList.addAll(pickupPath.nodes);
            }
            if (deliveryPath.nodes.size() > 1) {
                itineraryNodeList.addAll(deliveryPath.nodes.subList(1, deliveryPath.nodes.size()));
            }
            itineraryLinkList.addAll(pickupPath.links);
            itineraryLinkList.addAll(deliveryPath.links);
            if (itineraryLinkList.isEmpty() || itineraryNodeList.size() != itineraryLinkList.size() + 1) {
                failMatch.add(matchedPassengerId);
                return 1;
            }

            List<Double> pickupDistanceList = new ArrayList<>();
            if (activeCruisingLink != null) {
                pickupDistanceList.add(activeCruisingLink.getLength());
            }
            pickupDistanceList.addAll(pickupPath.links.stream()
                    .map(Link::getLength)
                    .collect(Collectors.toList()));
            List<Double> deliveryDistanceList = deliveryPath.links.stream()
                    .map(Link::getLength)
                    .collect(Collectors.toList());
            List<Double> distanceList = new ArrayList<>(pickupDistanceList);
            distanceList.addAll(deliveryDistanceList);
            List<VehicleStatus> statusList = new ArrayList<>();
            List<Long> passengerId = new ArrayList<>();
            for (int i =0; i< pickupDistanceList.size(); i++){
                statusList.add(VehicleStatus.PICKUP);
                passengerId.add((long) passenger.getOrderId());
            }
            for (int i =0; i< deliveryDistanceList.size(); i++){
                statusList.add(VehicleStatus.DELIVERY);
                passengerId.add((long) passenger.getOrderId());
            }

            // Pricing is calculated before committing the vehicle route. If routing/pricing
            // fails, the action is removed and cannot become a phantom match.
            pricingService.calculateTaxiPrice(matchedPassengerId, deliveryPath);

            VehicleStatus initialStatus = statusList.get(0);
            car.setRemainingTime(pickupTravelTime + deliveryPath.travelTime);
            car.setNextNodeIndex(1);
            car.setTimeToNextNode(activeCruisingLink == null
                    ? distanceList.get(0) / speed
                    : activeCruisingLinkRemainingTime);
            car.setDistanceList(distanceList);
            car.setStatusList(statusList);
            car.setPassengerIdList(passengerId);
            car.setItineraryNodeIdList(itineraryNodeList);
            car.setItineraryLinkList(itineraryLinkList);
            car.setCurrentNode(itineraryNodeList.get(0));
            car.setCurrentLink(itineraryLinkList.get(0));
            car.setCurrentLinkProgressed(activeCruisingLink != null);
            if (activeCruisingLink == null) {
                car.setLng(itineraryNodeList.get(0).getCoord().getX());
                car.setLat(itineraryNodeList.get(0).getCoord().getY());
            }
            if (VehicleStatus.CRUISING.equals(car.getVehicleStatus())) {
                car.setCruisingTime(simulator.getCurrentTime());
            }
            car.setVehicleStatus(initialStatus);

            car.setCurrentPassengerId(matchedPassengerId);
            if (activeCruisingLink == null && pickupPath.links.isEmpty()) {
                passenger.setGotPickupTime(simulator.getCurrentTime());
            }
            car.setCurrentPassengerWaitingTime(passenger.getWaitingTime());
        } catch (Exception e) {
            e.printStackTrace();
            failMatch.add(matchedPassengerId);
            return 1;
        }
        return 0;
    }
}
