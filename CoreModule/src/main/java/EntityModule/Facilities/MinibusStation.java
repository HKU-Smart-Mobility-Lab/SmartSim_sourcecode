package EntityModule.Facilities;

import EntityModule.Demand.Passenger;
import EntityModule.Transportation.Bus;
import EntityModule.Transportation.Minibus;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.SuperBuilder;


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
public class MinibusStation extends TransportationStation{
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
    private Node minibusNode;

    /**
     * Passengers switching route at this station, waiting to requeue
     */
    private Queue<Passenger> interchangingPassengers;

    /**
     * Passengers leaving bus network, finished their trip using bus service.
     */
    private List<Passenger> exitingPassengers;

    /**
     * Random generator for selecting bus route
     */
    private Random minibusRouteRandom;

    /**
     * for each bus that is still in boarding process, pass the bus instance to the current station and execute
     * boarding. First update the current station information of each passenger, then unload passengers. Lastly,
     * load passengers to bus as many as possible.
     * bus instances can only be passed in the bus is still in BOARDING status.
     *
     * @param arrivedMinibus the bus instance that is currently at this station and still qualified for boarding
     * @param currentTime current time
     */
    public void boardPassengers(Minibus arrivedMinibus, Integer currentTime) {
        // First update the station tracker for each passenger
        arrivedMinibus.getPassengerOnBoard().forEach((str, passengers) ->
                passengers.forEach(passenger -> {
                    passenger.setBusCurrentStation(this.stationName);
                    // TODO: add travel record
                    passenger.getBusTravelRecord().addTimeStamp(arrivedMinibus.getRouteID(), this.stationName, currentTime);
                }));

        // 1. unload passenger from bus
        List<Passenger> gettingOffPassengers = arrivedMinibus.unloadPassengers(this.stationName);
        // split the passengers into interchanging and exiting, depending on if they have any interchange left
        if (gettingOffPassengers != null && !gettingOffPassengers.isEmpty()) {
            gettingOffPassengers.forEach(passenger -> {
                if (passenger.getBusDestinationStation().equals(this.stationName)) {
                    this.exitingPassengers.add(passenger);
                } else {
                    this.interchangingPassengers.add(passenger);
                }
            });
        }

        // 2. if a bus has not reached terminal station, it also performs loading
        if (!arrivedMinibus.getCurrentStation().equals(arrivedMinibus.getTerminalStation())) {
            String queueToBoard = arrivedMinibus.getRouteID();

            // acquire the correct queue to dequeue first check if there is a queue for current route
            // since we only create key for this route when there are passenger waiting
            if (this.stationPlatform.containsKey(queueToBoard)) {
                Queue<Passenger> boardingQueue = this.stationPlatform.get(queueToBoard);
                List<Passenger> boardingPassengerList = new ArrayList<>();
                // calculate how many passengers can be boarded to the arrived bus, as much as possible
                int currentBusCapacity = arrivedMinibus.getCapacity() - arrivedMinibus.getPassengerOnBoardSize();
                int avaliableBoardingCount = Math.min(currentBusCapacity, boardingQueue.size());
                for (int i = 0; i < avaliableBoardingCount; i++) {
                    boardingPassengerList.add(boardingQueue.poll());
                }
                // load passengers to current bus
                arrivedMinibus.loadPassengers(boardingPassengerList);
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
    public void enterStation(List<Passenger> passengers) {
        passengers.forEach( passenger -> {
            Queue<List<String>> enterStationPlan = passenger.getBusRoutePlan();
            // check which station should passenger enter
            // FIXME: for now let's assume passenger selects a random route, can be optimized in future versions
            if (!enterStationPlan.isEmpty()) {
                List<String> routeCollection = enterStationPlan.poll();
                int randomIndex = this.minibusRouteRandom.nextInt(routeCollection.size());
                String routeToTake = routeCollection.get(randomIndex);
                if (!this.stationPlatform.containsKey(routeToTake)) {
                    this.stationPlatform.put(routeToTake, new ArrayDeque<>());
                }
                this.stationPlatform.get(routeToTake).add(passenger);
            } else {
                System.out.println("bus route plan is empty!");
            }
        });
    }

    /**
     * Called when updating passenger status, clearing leaving station container and get passengers leaving this station
     *
     * @return passengers that will leave this station
     */
    public List<Passenger> leaveStation() {
        List<Passenger> leavingPassengers = new ArrayList<>(this.exitingPassengers);
        // TODO: delete this test print
//        if (!leavingPassengers.isEmpty()) {
//            System.out.println("leaving passenger count at " + this.stationName + ": " + leavingPassengers.size());
//        }
        this.exitingPassengers.clear();
        return leavingPassengers;
    }
}