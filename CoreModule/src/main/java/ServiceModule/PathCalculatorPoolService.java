package ServiceModule;

import MainFunction.Simulator;
import router.DijkstraFactory;
import router.costcalculators.OnlyTimeDependentTravelDisutility;
import router.util.LeastCostPathCalculator;
import router.util.TravelDisutility;
import router.util.TravelTime;
import trafficmonitoring.FreeSpeedTravelTime;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

public class PathCalculatorPoolService {
    // Masked since Simulator.networkV2 is no longer static

//    private final BlockingQueue<LeastCostPathCalculator> calculators;
//    private static final int POOL_SIZE = Runtime.getRuntime().availableProcessors(); // Or any other suitable size
//
//    public PathCalculatorPoolService() {
//        calculators = new ArrayBlockingQueue<>(POOL_SIZE);
//        TravelTime travelTime = new FreeSpeedTravelTime();
//        TravelDisutility travelDisutility = new OnlyTimeDependentTravelDisutility(travelTime);
//        DijkstraFactory dijkstraFactory = new DijkstraFactory();
//
//        // Initialize pool with calculators
//        for (int i = 0; i < POOL_SIZE; i++) {
//            calculators.add(dijkstraFactory.createPathCalculator(
//                    Simulator.networkV2.network,
//                    travelDisutility,
//                    travelTime
//            ));
//        }
//    }
//
//    public LeastCostPathCalculator borrowCalculator() throws InterruptedException {
//        return calculators.take(); // Blocks if none available
//    }
//
//    public void returnCalculator(LeastCostPathCalculator calculator) {
//        calculators.offer(calculator);
//    }
}