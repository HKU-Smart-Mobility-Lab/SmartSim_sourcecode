package EntityModule.Facilities;

import EntityModule.Demand.Passenger;
import EntityModule.Transportation.Bus;
import OSMModule.ProcessedOsmNode;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;


import java.util.*;

import org.matsim.api.core.v01.network.Node;

/**
 * 公交车站
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/8/9 21:53
 */

@Setter
@Getter
@SuperBuilder
//public class BusStation extends TransportationStation {
//
//
//}
public class BusStation extends TransportationStation{
    // TODO: since TransportStation used superbuilder, update the commented code above when implementing bus station

    /**
     * passenger capacity of Bus station
     */
    private final int passengerCapacity;

    /**
     * name of the station
     */
    private String stationName;

    /**
     * passengers queueing for next bus, including new and interchanging passengers
     * for now, let's assume each passenger selects one route and queue only for that route
     * Thus, we only maintain a FIFO queue for each route that runs through this station
     */
    private Map<String, Queue<Passenger>> stationPlatform;

    /**
     * network node related to this bus station, will be used for network shortest path routing
     */
    private Node busNode;

    /**
     * Passengers switching route at this station, waiting to requeue
     */
    private Queue<Passenger> interchangingPassengers;

    /**
     * Passengers leaving bus network, finished their trip using bus service.
     */
    private List<Passenger> exitingPassengers;

    private Map<String, List<Passenger>> exitingPassengerMap;

    /**
     * Random generator for selecting bus route
     */
    private Random busRouteRandom;

    /**
     * all day passenger amount counter for each second
     */
    private Map<Integer, Integer> enteredPassengersCount;

    /**
     * switch for whether logging entered passenger count
     */
    private final boolean logEnteredPassengersCount;

    /**
     * for each bus that is still in boarding process, pass the bus instance to the current station and execute
     * boarding. First update the current station information of each passenger, then unload passengers. Lastly,
     * load passengers to bus as many as possible.
     * bus instances can only be passed in the bus is still in BOARDING status.
     *
     * @param arrivedBus the bus instance that is currently at this station and still qualified for boarding
     * @param currentTime current time
     */
    public void boardPassengers(Bus arrivedBus, Integer currentTime) {
        // First update the station tracker for each passenger
        arrivedBus.getPassengerOnBoard().forEach((str, passengers) ->
                passengers.forEach(passenger -> {
                    passenger.setBusCurrentStation(this.stationName);
                    // TODO: add travel record
                    passenger.getBusTravelRecord().addTimeStamp(arrivedBus.getRouteID(), this.stationName, currentTime);
                }));

        // 1. unload passenger from bus
        List<Passenger> gettingOffPassengers = arrivedBus.unloadPassengers(this.stationName);
        // split the passengers into interchanging and exiting, depending on if they have any interchange left
        if (gettingOffPassengers != null && !gettingOffPassengers.isEmpty()) {
            gettingOffPassengers.forEach(passenger -> {
                passenger.getBusTravelRecord().incrementOnBoardTime(currentTime);
                if (passenger.getBusDestinationStation().equals(this.stationName)) {
                    this.exitingPassengers.add(passenger);
                    if (!this.exitingPassengerMap.containsKey(arrivedBus.getRouteID())) {
                        this.exitingPassengerMap.put(arrivedBus.getRouteID(), new ArrayList<>());
                    }
                    this.exitingPassengerMap.get(arrivedBus.getRouteID()).add(passenger);
                } else {
                    this.interchangingPassengers.add(passenger);
                }
            });
        }

        // 2. if a bus has not reached terminal station, it also performs loading
        if (!arrivedBus.getCurrentStation().equals(arrivedBus.getTerminalStation())) {
            String queueToBoard = arrivedBus.getRouteID();

            // acquire the correct queue to dequeue first check if there is a queue for current route
            // since we only create key for this route when there are passenger waiting
            if (this.stationPlatform.containsKey(queueToBoard)) {
                Queue<Passenger> boardingQueue = this.stationPlatform.get(queueToBoard);
                List<Passenger> boardingPassengerList = new ArrayList<>();
                // calculate how many passengers can be boarded to the arrived bus, as much as possible
                int currentBusCapacity = arrivedBus.getCapacity() - arrivedBus.getPassengerOnBoardSize();
                int avaliableBoardingCount = Math.min(currentBusCapacity, boardingQueue.size());
                for (int i = 0; i < avaliableBoardingCount; i++) {
                    Passenger passengerToBoard = boardingQueue.poll();
                    passengerToBoard.getBusTravelRecord().incrementPlatformQueuingTime(currentTime);
                    // update time related statistics
                    passengerToBoard.getBusTravelRecord().setOnBoardTimeTracker(currentTime);
                    boardingPassengerList.add(passengerToBoard);
                }
                // load passengers to current bus
                arrivedBus.loadPassengers(boardingPassengerList);
            }
        }
    }

    /**
     * called by BusNetwork.passengerUpdate(). no matter passengers are new to bus network or interchanging from another
     * route, caller will merge them into one list and send as parameter. this function reads each passenger in the list
     * and decides which route queue to insert the passenger for waiting buses.
     *
     * @param passengers list of passengers waiting to queue up for next bus
     */
    public void enterStation(List<Passenger> passengers, int currentTime) {
        passengers.forEach( passenger -> {
            Queue<List<String>> enterStationPlan = passenger.getBusRoutePlan();
            // check which station should passenger enter
            // FIXME: for now let's assume passenger selects a random route, can be optimized in future versions
            if (!enterStationPlan.isEmpty()) {
                List<String> routeCollection = enterStationPlan.poll();
                int randomIndex = this.busRouteRandom.nextInt(routeCollection.size());
                String routeToTake = routeCollection.get(randomIndex);
                if (!this.stationPlatform.containsKey(routeToTake)) {
                    this.stationPlatform.put(routeToTake, new ArrayDeque<>());
                }
                this.stationPlatform.get(routeToTake).add(passenger);
                passenger.getBusTravelRecord().setPlatformQueuingTracker(currentTime);
            } else {
                System.out.println("bus route plan is empty!");
            }
        });
        // TODO: current waiting passengers instead

        if (this.logEnteredPassengersCount) {
            enteredPassengersCount.put(currentTime, stationPlatform.values().stream().mapToInt(Queue::size).sum());
        }
    }

    /**
     * Called when updating passenger status, clearing leaving station container and get passengers leaving this station
     *
     * @return passengers that will leave this station
     */
    public Map<String, List<Passenger>> leaveStation() {
//        List<Passenger> leavingPassengers = new ArrayList<>(this.exitingPassengers);
//        this.exitingPassengers.clear();
//        return leavingPassengers;

        Map<String, List<Passenger>> leavingPassengerMap = new HashMap<>(this.exitingPassengerMap);
        this.exitingPassengerMap = new HashMap<>();
        return leavingPassengerMap;

    }

    public int getCurrentWaitingPassengerCount() {
        return this.stationPlatform.values().stream().mapToInt(Queue::size).sum();
    }
}