package ServiceModule;

import EntityModule.Demand.Passenger;
import EntityModule.Transportation.PrivateCar;
import EntityModule.Transportation.VehicleStatus;
import MainFunction.Simulator;
import OSMModule.NetworkV2;
import lombok.Getter;
import lombok.Setter;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;
import org.springframework.util.CollectionUtils;
import router.DijkstraFactory;
import router.costcalculators.OnlyTimeDependentTravelDisutility;
import router.speedy.SpeedyALTFactory;
import router.util.LeastCostPathCalculator;
import router.util.TravelDisutility;
import router.util.TravelTime;
import trafficmonitoring.FreeSpeedTravelTime;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 私家车司机状态更新
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2024/1/27 12:37
 */
@Getter
@Setter
public class PrivateCarService{

    public static int PRIVATE_COUNT = 0;

    public static int NO_PATH_NO_NODES = 0;

    public static int NO_LINKS = 0;

    public static int EXCEPTION = 0;

    public static NetworkV2 networkV2;

    public boolean carStatusUpdate(Passenger passenger, PrivateCar privateCar) {
        try {
            Coord passengerCoord = new Coord(passenger.getOriginLng(), passenger.getOriginLat());
            Coord desCoord = new Coord(passenger.getDestLng(), passenger.getDestLat());
            Node passengerNode = NetworkUtils.getNearestNode(networkV2.network, passengerCoord);
            Node desNode = NetworkUtils.getNearestNode(networkV2.network, desCoord);
            // 多线程避免线程之间共用上下文导致死锁
            TravelTime travelTime = new FreeSpeedTravelTime();
            TravelDisutility travelDisutility = new OnlyTimeDependentTravelDisutility(travelTime);
            DijkstraFactory dijkstraFactory = new DijkstraFactory();
            LeastCostPathCalculator router = dijkstraFactory.createPathCalculator(networkV2.network, travelDisutility, travelTime);
//          dijkstraFactory.setPreProcessData(Simulator.preProcessData2);
//            SpeedyDijkstraFactory speedyDijkstraFactory = new SpeedyDijkstraFactory();
//            LeastCostPathCalculator router = speedyDijkstraFactory.createPathCalculator(Simulator.networkV2.network, travelDisutility, travelTime);
//            SpeedyALTFactory speedyALTFactory = new SpeedyALTFactory();
//            LeastCostPathCalculator router = speedyALTFactory.createPathCalculator(Simulator.networkV2.network, travelDisutility, travelTime);

//            LeastCostPathCalculator router = new AStarLandmarksFactory(10).createPathCalculator(Simulator.networkV2.network, travelDisutility, travelTime);
            LeastCostPathCalculator.Path deliveryPath =
                    router.calcLeastCostPath(passengerNode, desNode, 0, null, null);
            if (deliveryPath == null || CollectionUtils.isEmpty(deliveryPath.nodes)) {
                NO_PATH_NO_NODES +=1;
                return false;
            }
            if (CollectionUtils.isEmpty(deliveryPath.links)) {
                NO_LINKS +=1;
                return false;
            }
            privateCar.setRemainingTime(deliveryPath.travelTime);
            List<Node> itineraryNodeList = new ArrayList<>(deliveryPath.nodes);
            List<Link> itineraryLinkList = new ArrayList<>(deliveryPath.links);
            List<Double> deliveryDistanceList = deliveryPath.links.stream()
                    .map(Link::getLength)
                    .collect(Collectors.toList());
            List<VehicleStatus> deliveryStatus = new ArrayList<>();
            List<Long> passengerId = new ArrayList<>();
            for (int i =0; i< deliveryDistanceList.size(); i++){
                deliveryStatus.add(VehicleStatus.DELIVERY);
                passengerId.add((long) passenger.getOrderId());
            }
            privateCar.setNextNodeIndex(1);
            privateCar.setTimeToNextNode(deliveryDistanceList.get(0)/Simulator.DEFAULT_SPEED);
            privateCar.setDistanceList(deliveryDistanceList);
            privateCar.setStatusList(deliveryStatus);
            privateCar.setPassengerIdList(passengerId);
            privateCar.setItineraryNodeIdList(itineraryNodeList);
            privateCar.setItineraryLinkList(itineraryLinkList);
            privateCar.setCurrentNode(itineraryNodeList.get(0));
            privateCar.setCurrentLink(itineraryLinkList.get(0));
            privateCar.setStartTime(passenger.getStartTime());

            // Creating private cars as offline, then switch to delivery in statusUpdate()
            privateCar.setVehicleStatus(VehicleStatus.DELIVERY);
//            privateCar.setVehicleStatus(VehicleStatus.OFFLINE);
            PRIVATE_COUNT++;
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            EXCEPTION += 1;
            return false;
        }


    }
    public boolean preparePrivateCar(Passenger passenger, PrivateCar privateCar) {
        try {
            Coord passengerCoord = new Coord(passenger.getOriginLng(), passenger.getOriginLat());
            Coord desCoord = new Coord(passenger.getDestLng(), passenger.getDestLat());
            Node passengerNode = NetworkUtils.getNearestNode(networkV2.network, passengerCoord);
            Node desNode = NetworkUtils.getNearestNode(networkV2.network, desCoord);
            // 多线程避免线程之间共用上下文导致死锁
            TravelTime travelTime = new FreeSpeedTravelTime();
            TravelDisutility travelDisutility = new OnlyTimeDependentTravelDisutility(travelTime);
            DijkstraFactory dijkstraFactory = new DijkstraFactory();
            LeastCostPathCalculator router = dijkstraFactory.createPathCalculator(networkV2.network, travelDisutility, travelTime);
//          dijkstraFactory.setPreProcessData(Simulator.preProcessData2);
//            SpeedyDijkstraFactory speedyDijkstraFactory = new SpeedyDijkstraFactory();
//            LeastCostPathCalculator router = speedyDijkstraFactory.createPathCalculator(Simulator.networkV2.network, travelDisutility, travelTime);
//            SpeedyALTFactory speedyALTFactory = new SpeedyALTFactory();
//            LeastCostPathCalculator router = speedyALTFactory.createPathCalculator(Simulator.networkV2.network, travelDisutility, travelTime);

//            LeastCostPathCalculator router = new AStarLandmarksFactory(10).createPathCalculator(Simulator.networkV2.network, travelDisutility, travelTime);
            LeastCostPathCalculator.Path deliveryPath =
                    router.calcLeastCostPath(passengerNode, desNode, 0, null, null);
            if (deliveryPath == null || CollectionUtils.isEmpty(deliveryPath.nodes)) {
                NO_PATH_NO_NODES +=1;
                return false;
            }
            if (CollectionUtils.isEmpty(deliveryPath.links)) {
                NO_LINKS += 1;
                return false;
            }
            privateCar.setRemainingTime(deliveryPath.travelTime);
            List<Node> itineraryNodeList = new ArrayList<>(deliveryPath.nodes);
            List<Link> itineraryLinkList = new ArrayList<>(deliveryPath.links);
            List<Double> deliveryDistanceList = deliveryPath.links.stream()
                    .map(Link::getLength)
                    .collect(Collectors.toList());
            List<VehicleStatus> deliveryStatus = new ArrayList<>();
            List<Long> passengerId = new ArrayList<>();
            for (int i = 0; i < deliveryDistanceList.size(); i++) {
                deliveryStatus.add(VehicleStatus.DELIVERY);
                passengerId.add((long) passenger.getOrderId());
            }
            privateCar.setNextNodeIndex(1);
            privateCar.setTimeToNextNode(deliveryDistanceList.get(0) / Simulator.DEFAULT_SPEED);
            privateCar.setDistanceList(deliveryDistanceList);
            privateCar.setStatusList(deliveryStatus);
            privateCar.setPassengerIdList(passengerId);
            privateCar.setItineraryNodeIdList(itineraryNodeList);
            privateCar.setItineraryLinkList(itineraryLinkList);
            privateCar.setCurrentNode(itineraryNodeList.get(0));
            privateCar.setCurrentLink(itineraryLinkList.get(0));
            privateCar.setStartTime(passenger.getStartTime());

            // Creating private cars as offline, then switch to delivery in statusUpdate()
            privateCar.setVehicleStatus(VehicleStatus.DELIVERY);
//            privateCar.setVehicleStatus(VehicleStatus.OFFLINE);
            return true;
        } catch (Exception e) {
            e.printStackTrace();
            EXCEPTION += 1;
            return false;
        }
    }
}
