package EntityModule.Demand;

import EntityModule.Facilities.StationCode;
import RoutingModule.BusTravelPlan;
import RoutingModule.MTRTravelPlan;
import RoutingModule.TravelPlan;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.*;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/8/9 22:53
 */
@Setter
@Getter
@NoArgsConstructor
public class Passenger {
    /**
     * 乘客id
     */
    private int passengerId;

    /**
     * 订单id
     */
    private int orderId = 0;

    /**
     * 起点nodeID
     */
    private long originId = 0;

    /**
     * 起点纬度
     */
    private double originLat = 0.0;

    /**
     * 起点经度
     */
    private double originLng = 0.0;

    /**
     * 终点nodeID
     */
    private long destId = 0;

    /**
     * 终点纬度
     */
    private double destLat = 0.0;

    /**
     * 终点经度
     */
    private double destLng = 0.0;

    /**
     * 订单距离
     */
    private double tripDistance = 0.0;

    /**
     * 订单发起时间
     */
    private int startTime = 0;

    /**
     * 订单等待时间
     */
    private int waitingTime = 0;

    /**
     * 订单接单时间
     */
    private int gotPickupTime = 0;

    /**
     * 起点gridID
     */
    private int originRegionId = 0;

    /**
     * 终点gridID
     */
    private int destRegionId = 0;

    /**
     * 行程的nodeID列表
     */
    private List<Integer> itineraryNodeIdList = new ArrayList<>();

    /**
     * 行程列表节点间距
     */
    private List<Double> itinerarySegmentDisList = new ArrayList<>();

    /**
     * 旅行时间
     */
    private int tripTime = 0;

    /**
     * 强化学习使用的designedReward
     */
    private double designedReward = 0.0;

    /**
     * 订单取消概率
     */
    private double cancelProb = 0.0;

    /**
     * 乘客出行倾向
     */
    private List<TravelPlan> travelPlans = new ArrayList<>();

    /**
     * 以下为铁路用
     */

    /**
     * 乘客在铁路系统内的搭乘方案
     */
    private MTRTravelPlan passengerMTRTravelPlan;

    /**
     * 乘客在铁路系统的始发站
     */
    private StationCode mtrOriginStation;

    /**
     * 乘客在铁路系统的终点站
     */
    private StationCode mtrDestinationStation;

    /**
     * 乘客在铁路系统内当前所在站点
     */
    private StationCode mtrCurrentStation;

    /**
     * 乘客在铁路系统需要经过的换乘站
     * e.g. from HKU to LOW: [ADM]
     */
    private Queue<StationCode> mtrInterchangeStationQueue;

    /**
     * 乘客在铁路系统内需要进入的车站
     * e.g. from HKU to LOW: [HKU, ADM]
     */
    private Queue<StationCode> mtrEnterStationQueue;

    /**
     * 乘客在MTR系统内换乘所需的剩余时间，暂时假设全部2分钟
     */
    private int remainingInterchangeWalkingTime;

    /**
     * 进入铁路系统的时间
     */
    private int enterMTRTime;

    /**
     * 离开铁路系统的时间
     */
    private int leaveMTRTime;

    /**
     * 乘客在铁路系统内的行程记录
     */
    private TravelRecord mtrTravelRecord;

    /**
     * 以下为Bus用
     */

    /**
     * 乘客在公交系统内的起点站
     */
    private String busOriginStation;

    /**
     * 乘客在公交系统内的终点站
     */
    private String busDestinationStation;

    /**
     * 乘客在公交系统内的当前站
     */
    private String busCurrentStation;

    /**
     * 乘客在公交系统内经过的换乘站
     */
    private Queue<String> busInterchangeStationQueue;

    /**
     * 乘客在公交系统内需要进入的车站
     */
    private Queue<String> busEnterStationQueue;

    /**
     * 乘客在公交系统内每段路可以搭乘的公交线路
     */
    private Queue<List<String>> busRoutePlan;

    /**
     * 乘客在公交系统内的出行方案
     */
    private BusTravelPlan passengerBusTravelPlan;

    /**
     * 乘客在公交系统内的出行记录
     */
    private TravelRecord busTravelRecord;

    /**
     * 进入公交系统的时间
     */
    private int enterBusTime;

    /**
     * 离开公交系统的时间
     */
    private int leaveBusTime;

    /**
     * helper method for constructing MTR related fields of each passenger
     */
    private void importMTRTravelPlan () {
        this.mtrInterchangeStationQueue = new ArrayDeque<>();
        this.mtrEnterStationQueue = new ArrayDeque<>();
        this.mtrEnterStationQueue.add(this.mtrOriginStation);
        for (StationCode interchangeStation : this.passengerMTRTravelPlan.getInterchangeSequence()) {
            this.mtrEnterStationQueue.add(interchangeStation);
            this.mtrInterchangeStationQueue.add(interchangeStation);
        }
    }

    /**
     * helper method to import the travel plan of a bus taker
     */
    private void importBusTravelPlan () {
        this.busInterchangeStationQueue = new ArrayDeque<>();
        this.busEnterStationQueue = new ArrayDeque<>();
        this.busRoutePlan = new ArrayDeque<>();

        for (String interchangeStation : this.passengerBusTravelPlan.getStationSequence()) {
            this.busInterchangeStationQueue.add(interchangeStation);
            this.busEnterStationQueue.add(interchangeStation);
        }
        // remove the first station
        this.busInterchangeStationQueue.poll();

        for (List<String> list : this.passengerBusTravelPlan.getRouteSequence()) {
            // Create a new List to hold the copied Strings.
            List<String> copiedList = new ArrayList<>(list);
            // Add the copied List to the new Queue.
            this.busRoutePlan.offer(copiedList);
        }
    }

    /**
     * Constructor of Passenger class for MTR
     * @param id unique passenger id
     * @param origin passenger's origin station in the mtr service
     * @param destination passenger's destination station in the mtr service
     * @param mtrTravelPlan passenger's best travel plan from origin to destination station
     */
    public Passenger(int id, StationCode origin, StationCode destination, MTRTravelPlan mtrTravelPlan) {
        this.passengerId = id;
        this.mtrOriginStation = origin;
        this.mtrDestinationStation = destination;
        this.passengerMTRTravelPlan = mtrTravelPlan;
        this.importMTRTravelPlan();
        this.mtrTravelRecord = new TravelRecord();
    }


    /**
     * Constructor of Passenger class for bus
     * @param id unique passenger id
     * @param origin passenger's origin station in the bus service
     * @param destination passenger's destination station in the mtr service
     * @param busTravelPlan passenger's best travel plan from origin to destination station
     */
    public Passenger(int id, String origin, String destination, BusTravelPlan busTravelPlan) {
        this.passengerId = id;
        this.busOriginStation = origin;
        this.busDestinationStation = destination;
        this.passengerBusTravelPlan = busTravelPlan;
        this.importBusTravelPlan();
        // TODO: add a bus travel record class
        this.busTravelRecord = new TravelRecord();
    }

}
