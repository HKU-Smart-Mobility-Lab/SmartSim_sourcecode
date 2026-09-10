package RoutingModule;

import EntityModule.Demand.Passenger;
import EntityModule.Transportation.Car;
import EntityModule.Transportation.Vehicle;
import MainFunction.Simulator;
import OSMModule.NetworkV2;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.router.DijkstraFactory;
import org.matsim.core.router.costcalculators.OnlyTimeDependentTravelDisutility;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;
import org.matsim.core.trafficmonitoring.FreeSpeedTravelTime;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static RoutingModule.ShortedPath.costMatrix;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/12/10 18:37
 */
public class CalPathWorker extends Thread {
    private static final Logger LOGGER = LogManager.getLogger(NetworkV2.class);

    private final CountDownLatch latch;

    public Passenger passenger;
    public List<Car> vehicles;

    public int passengerIndex;

    public CalPathWorker(CountDownLatch latch, Passenger passenger, List<Car> vehicles, int passengerIndex) {
        this.latch = latch;
        this.passenger = passenger;
        this.vehicles = vehicles;
        this.passengerIndex = passengerIndex;
    }

    @Override
    public void run() {
        // 模拟任务耗时
        double[] costMatrixTemp = new double[vehicles.size()];
        TravelTime travelTime = new FreeSpeedTravelTime();
        TravelDisutility travelDisutility = new OnlyTimeDependentTravelDisutility(travelTime);

        // Masked since Simulator.networkV2 is no longer static
//        LeastCostPathCalculator router =
//            new DijkstraFactory().createPathCalculator(Simulator.networkV2.network, travelDisutility, travelTime);;
//        try {
//            for (int r = 0; r < vehicles.size(); r++) {
//                Vehicle car = vehicles.get(r);
//                Coord passengerCoord = new Coord(passenger.getDestLng(), passenger.getDestLat());
//                Coord carCoord = new Coord(car.getLng(), car.getLat());
//                Node passengerNode = NetworkUtils.getNearestNode(Simulator.networkV2.network, passengerCoord);
//                Node carNode = NetworkUtils.getNearestNode(Simulator.networkV2.network, carCoord);
////                Node passengerNode = NetworkUtils.createNode(Id.createNodeId(passenger.getOrderId()));
////                Node carNode = NetworkUtils.createNode(Id.createNodeId(car.getId()));
//
//                LeastCostPathCalculator.Path path = router.calcLeastCostPath(passengerNode, carNode, 0, null, null);
//                if (path != null) {
//                    costMatrixTemp[r] = path.travelTime;
//                } else {
//                    costMatrixTemp[r] = Double.MAX_VALUE;
//                }
//            }
//            costMatrix[passengerIndex] = costMatrixTemp;
//            LOGGER.info("Finished the job!");
//        } finally {
//            latch.countDown();
//
//        }
    }
}
