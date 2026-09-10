package RoutingModule;

import EntityModule.Demand.Passenger;
import EntityModule.Transportation.Car;
import EntityModule.Transportation.Vehicle;
import EntityModule.Transportation.VehicleStatus;
import MainFunction.Simulator;
import RoutingModule.MatchingValue;
import Utils.SimUtil;
import com.google.inject.spi.TypeEncounter;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

import static java.time.LocalTime.now;

/**
 * The type Shorted path.
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023 /4/22 17:15
 */

@Service
public class ShortedPath {

    public static double[][] costMatrix;
    public static final ExecutorService executorService = Executors.newFixedThreadPool(10);

    public Map<Integer, MatchingValue> achieveMatchRes(List<Passenger> passengers, List<Car> vehicles, List<TravelPlan> travelPlans){
        List<Double> disList = new ArrayList<>();
        Map<Integer,MatchingValue> matchRes = new HashMap<>();

        // 基于匈牙利算法匹配方案
//        System.out.println("开始获取cost：" + now());
//        if (passengers.size()<1 || vehicles.size() < 1){
//            return new HashMap<>();
//        }
////        double[][] costMatrix = generateCostMatrix(passengers, vehicles);
//        double[][] costMatrix = generateCostMatrixByDistance(passengers, vehicles);
////        System.out.println("开始用匈牙利算法：" + now());
//        int[] assignments = new HungarianAlgorithm(costMatrix).execute();
////        System.out.println("匈牙利算法结束：" + now());
//
//        for (int i = 0; i < assignments.length; i++){
//            if (assignments[i] != -1 && costMatrix[i][assignments[i]] != Double.MAX_VALUE){
//                MatchingValue matchingValue = new MatchingValue(travelPlans.get(i), vehicles.get(assignments[i]).getId());
//                matchRes.put(passengers.get(i).getOrderId(), matchingValue);
//            }
//        }
        // 自己实现方案，存在匹配问题
        for (Passenger passenger : passengers){
            for (Car car : vehicles){
                double distance = SimUtil.getDistance(passenger.getOriginLng(), passenger.getOriginLat(), car.getLng(), car.getLat());
                disList.add(distance);
            }
        }
        Set<Integer> passengerIndexes = new HashSet<>();
        Set<Integer> carIndexes = new HashSet<>();
        // 未匹配订单全部匹配或者空闲司机全部运作中，结束匹配流程
        while(passengerIndexes.size() < passengers.size() && carIndexes.size() < vehicles.size()) {
            int minIndex = getMinIndex(disList, passengerIndexes, carIndexes, vehicles.size());
            if (minIndex == -1) {
                break;
            }
            int passengerIndex = minIndex/vehicles.size();
            int carIndex = minIndex%vehicles.size();
            passengerIndexes.add(passengerIndex);
            carIndexes.add(carIndex);
            MatchingValue matchingValue = new MatchingValue(travelPlans.get(passengerIndex), vehicles.get(carIndex).getId());

            matchRes.put(passengers.get(passengerIndex).getOrderId(), matchingValue);
        }
        return matchRes;
    }

    public Map<Integer, MatchingValue> achieveMatchResByNearest(
            List<Passenger> passengers, List<Car> vehicles, List<TravelPlan> travelPlans, Integer matchingRadius){
        Map<Integer,MatchingValue> matchRes = new HashMap<>();

        Set<Integer> alreadyMatchedCarIds = new HashSet<>();
        for (int passengerIndex = 0; passengerIndex < passengers.size(); passengerIndex ++ ){
            for (Car vehicle : vehicles) {
                Passenger passenger = passengers.get(passengerIndex);
                double distance = SimUtil.getDistance(passenger.getOriginLng(), passenger.getOriginLat(), vehicle.getLng(), vehicle.getLat());
                if (distance < matchingRadius && !alreadyMatchedCarIds.contains(vehicle.getId())) {
                    MatchingValue matchingValue = new MatchingValue(travelPlans.get(passengerIndex), vehicle.getId());
                    matchRes.put(passengers.get(passengerIndex).getOrderId(), matchingValue);
                    alreadyMatchedCarIds.add(vehicle.getId());
                }
            }
        }
        return matchRes;
    }

    /**
     * Greedily assigns at most one available taxi to each request, while
     * enforcing the configured great-circle matching radius.  The old grid
     * predicate could accept cells many kilometres apart because it compared
     * flattened grid identifiers with an inequality.
     */
    public Map<Integer, MatchingValue> achieveMatchResByGridMatch(
            List<Passenger> passengers, List<Car> vehicles,
            List<TravelPlan> travelPlans, int matchingRadius){
        if (matchingRadius < 0) {
            throw new IllegalArgumentException("matchingRadius must be non-negative");
        }
        if (passengers.size() != travelPlans.size()) {
            throw new IllegalArgumentException("Each passenger must have the corresponding travel plan");
        }
        Map<Integer,MatchingValue> matchRes = new HashMap<>();

        Set<Integer> alreadyMatchedCarIds = new HashSet<>();
        // Preserve the existing first-feasible greedy policy, but make its
        // feasibility test physically meaningful and deterministic.
        for (int passengerIndex = 0; passengerIndex < passengers.size(); passengerIndex ++ ){
            Passenger passenger = passengers.get(passengerIndex);
            for (Car vehicle : vehicles) {
                if (alreadyMatchedCarIds.contains(vehicle.getId())) {
                    continue;
                }
                double distance = SimUtil.getDistance(
                        passenger.getOriginLng(), passenger.getOriginLat(),
                        vehicle.getLng(), vehicle.getLat());
                if (distance <= matchingRadius) {
                    MatchingValue matchingValue = new MatchingValue(travelPlans.get(passengerIndex), vehicle.getId());
                    matchRes.put(passenger.getOrderId(), matchingValue);
                    alreadyMatchedCarIds.add(vehicle.getId());
                    break;
                }
            }
        }
        return matchRes;
    }

    private int getMinIndex(List<Double> disList, Set<Integer> x, Set<Integer> y, int carLength) {
        if (disList == null || disList.isEmpty()) {
            throw new IllegalArgumentException("List不能为空");
        }

        int minIndex = 0; // 初始化最小值的下标为0
        double minValue = Double.MAX_VALUE; // 初始化最小值为List的第一个元素

        for (int i = 1; i < disList.size(); i++) {
            double currentValue = disList.get(i);
            int xIndex = i/carLength;
            int yIndex = i%carLength;

//            if (currentValue > 10000){
//                return -1;
//            }
            if (currentValue < minValue && !x.contains(xIndex) && !y.contains(yIndex)) {
                minValue = currentValue;
                minIndex = i;
            }
        }

        return minIndex;
    }

    private double[][] generateCostMatrix(List<Passenger> passengers, List<Car> vehicles) {
        costMatrix = new double[passengers.size()][vehicles.size()];
        try {
            CountDownLatch countDownLatch = new CountDownLatch(passengers.size());
            for (int v = 0; v < passengers.size(); v++) {
                Runnable CalPathWorker = new CalPathWorker(countDownLatch, passengers.get(v), vehicles, v);
                executorService.execute(CalPathWorker);
            }
            countDownLatch.await();
        } catch (InterruptedException e){
            e.printStackTrace();
        } finally {
//            executorService.shutdown();
        }
        return costMatrix;
    }

    private double[][] generateCostMatrixByDistance(List<Passenger> passengers, List<Car> vehicles) {
        double[][] disList = new double[passengers.size()][vehicles.size()];
        for (int v = 0; v < passengers.size(); v++){
            for (int r = 0; r < vehicles.size(); r++){
                double distance = SimUtil.getDistance(passengers.get(v).getOriginLng(), passengers.get(v).getOriginLat(), vehicles.get(r).getLng(), vehicles.get(r).getLat());
                if (distance > 500) {
                    disList[v][r] = Double.MAX_VALUE;
                } else{
                    disList[v][r] = distance;
                }
            }
        }
        return disList;
    }
}
