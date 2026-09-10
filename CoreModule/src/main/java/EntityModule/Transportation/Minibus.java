package EntityModule.Transportation;

import EntityModule.Demand.Passenger;
import lombok.Getter;
import lombok.Setter;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.router.util.LeastCostPathCalculator;

import java.util.*;
import java.util.stream.Collectors;

/**
 * The type Bus.
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023 /4/22 17:21
 */

@Setter
@Getter
public class Minibus extends PublicVehicle{

    /**
     * the default speed of bus instance
     */
    private final double DEFAULT_SPEED = 12;

    /**
     * the default passenger capacity of a bus
     */
    private final int capacity = 16;

    /**
     * counter of how many passengers are currently on board
     */
    private int passengerOnBoardSize = 0;

    /**
     * Since we used a copy to initialize this LinkedList, just use poll to get next station
     */
    private LinkedList<String> routePlanName;

    /**
     * the Nodes that will be experienced to next station, Notice that this map should not be modified
     */
    private Map<String, LeastCostPathCalculator.Path> routePlanPaths;

    /**
     * list of distances to next node
     */
    private List<Double> distanceList;

    /**
     * the route name of current bus. E.g. CTB_N23_I
     */
    private String routeID;

    /**
     * the origin station's name of current bus
     */
    private String originStation;

    /**
     * the terminal station's name of current bus
     */
    private String terminalStation;

    /**
     * the current station's name
     */
    private String currentStation;

    /**
     * the next station's name
     */
    private String nextStation;

    /**
     * Not used. designed to record the Node of next station
     */
    @Deprecated
    private Node nextNode;

    /**
     * current Node of this bus
     */
    private Node currentNode;

    /**
     * Index of network node on the Path that is working on
     */
    private int nextNodeIndex;

    /**
     * time to next network node on the Path that is working on
     */
    private double timeToNextNode;

    /**
     * assume it takes 20 seconds for each bus to board/unboard passengers
     */
    private final int boardingTime = 20;

    /**
     * countdown of how much time left for current bus to board
     */
    private int remainingBoardingTime = 20;

    /**
     * status of this bus, BOARDING/RUNNING/FINISHED
     */
    private PublicVehicleStatus status = PublicVehicleStatus.BOARDING;

    /**
     * container of passengers on board. key is the target station of passenger on current route
     */
    private Map<String, List<Passenger>> passengerOnBoard;

    /**
     * since sometimes shortest path can't be calculated, use this flag to control whether to use road network or timer
     */
    private boolean shortTrip;

    /**
     * assume it takes 30 seconds to complete a very short bus trip between two adjacent stations on map
     */
    private final int shortTripTime = 30;

    /**
     * current remaining time to complete a short trip
     */
    private int remainingShortTripTime;

    public Minibus (String originStation, String terminalStation, LinkedList<String> routePlanName,
                    Map<String, LeastCostPathCalculator.Path> routePlanPaths, String routeID){
        this.originStation = originStation;
        this.terminalStation = terminalStation;
        this.currentStation = originStation;
        this.routePlanName = routePlanName;
        this.routePlanPaths = routePlanPaths;
        this.routeID = routeID;
        this.shortTrip = false;
        this.remainingShortTripTime = this.shortTripTime;
    }

    /**
     * unload passengers at certain station, and update passengerOnBoardSize
     * @param stationCode the station name to unload passengers
     * @return the list of passengers getting off
     */
    public List<Passenger> unloadPassengers(String stationCode) {
        try {
            if (this.passengerOnBoard.containsKey(stationCode)) {
                List<Passenger> passengersLeaving = this.passengerOnBoard.remove(stationCode);
                this.passengerOnBoardSize -= passengersLeaving.size();
                // TODO: delete this test print
//                if (!passengersLeaving.isEmpty()) {
//                    System.out.println("Passenger getting off at " + passengersLeaving.get(0).getBusCurrentStation());
//                }
                return passengersLeaving;
            } else {
                return null;
            }
        } catch (NoSuchElementException e) {
            System.err.println(e.getMessage());
            return new ArrayList<>();
        }
    }

    /**
     * load passengers to current bus, and update passengerOnBoardSize
     * @param boardingPassengers passengers that are boarding this bus
     */
    public void loadPassengers(List<Passenger> boardingPassengers) {
        // insert each passenger to corresponding bucket on board.
        boardingPassengers.forEach(passenger -> {
            String targetStation = getStationCode(passenger);

            // If the map does not contain a list for this station, create a new list
            this.passengerOnBoard.computeIfAbsent(targetStation, k -> new ArrayList<>());

            // Add the passenger to the list for their target station
            this.passengerOnBoard.get(targetStation).add(passenger);
        });
        this.passengerOnBoardSize += boardingPassengers.size();
    }

    /**
     * helper method to get the next target station for a passenger
     * @param passenger
     * @return the next target station String
     */
    private String getStationCode(Passenger passenger) {
        Queue<String> interchangePlan = passenger.getBusInterchangeStationQueue();
        String targetStation;
        // bus interchange plan is called path, which includes origin and destination
        if (interchangePlan.isEmpty()) {
            targetStation = passenger.getBusDestinationStation();
        } else {
            // passenger should use the first element at the target station on the current route
            targetStation = interchangePlan.poll();
        }
        return targetStation;
    }

    /**
     * Only called if the bus is not at boarding state. The bus will perform the same logic as cars: first update the
     * currentNode according to the nextNodeIndex recorded in last round, then move as much as possible. If the bus is
     * able to move to the target on current path, switch boarding to true, and upper level will perform passenger
     * loading and new route reading.
     * @param deltaT
     * @return
     */
    public void moveMinibus(int deltaT){
        // TODO: update boarding status and routing status
        // First check if the bus has arrived at the next stop
        if (this.status == PublicVehicleStatus.RUNNING) {
            if (!this.shortTrip) {
                // update currentNode of this bus
                Node newNode = this.getItineraryNodeIdList().get(this.nextNodeIndex - 1);
                this.setLat(newNode.getCoord().getY());
                this.setLng(newNode.getCoord().getX());
                this.currentNode = newNode;

                double timeToNextNode = this.timeToNextNode;
                int currentIndex = this.nextNodeIndex - 1;

                while ((timeToNextNode <= deltaT) && currentIndex + 1 < this.getItineraryNodeIdList().size()) {
//                    List<Link> links =
//                            new ArrayList<>(this.getItineraryNodeIdList().get(currentIndex).getInLinks().values());
//                    double nextNodeTime;
//                    if (CollectionUtils.isEmpty(links)) {
//                        nextNodeTime = this.distanceList.get(currentIndex - 1) / DEFAULT_SPEED * 3.6;
//                    } else {
//                        nextNodeTime = this.distanceList.get(currentIndex - 1) / links.get(0).getFreespeed() * 3.6;
//                    }
                    double nextNodeTime = this.distanceList.get(currentIndex) / this.getSpeed();
                    currentIndex += 1;
                    // it takes timeToNextNode to the currentIndex node. once timeToNextNode > deltaT, we halt the loop
                    timeToNextNode += nextNodeTime;
                }
                // keep consuming nodes until no more nodes on the current path, or cannot reach the next node

                // if bus can reach the next target station, change boarding to true
                if (currentIndex + 1 == this.getItineraryNodeIdList().size()){
                    this.status = PublicVehicleStatus.BOARDING;
                } else {
                    this.nextNodeIndex = currentIndex + 1;
                    this.timeToNextNode = timeToNextNode - deltaT;
                }
            } else {
                this.remainingShortTripTime -= deltaT;
                if (remainingShortTripTime <= 0) {
                    this.status = PublicVehicleStatus.BOARDING;
                }
            }
        }
    }

    /**
     * Only called if the bus is currently at boarding state. Load the network node list plan to next station, and
     * switch to FINISHED if bus has reached terminal station.
     */
    public void prepareMinibus() {
        // First check if the bus has reached terminal station. If reached terminal, it should switch to FINISHED
        if (this.nextStation == null) {
            // this will be triggered when the bus has reached terminal station and finished unloading
            this.status = PublicVehicleStatus.FINISHED;
        } else {
            // TODO: check where did we use currentStation, modify the if statement above to if (nextStation == null)
            // bus has arrived at the next station, its current station should be the same as next station
            this.currentStation = this.nextStation;
            // switch back to running
            this.status = PublicVehicleStatus.RUNNING;
            // restore boarding time to default
            this.remainingBoardingTime = this.boardingTime;

            // retrieve the next station
            if (this.routePlanName.isEmpty()) {
                this.nextStation = null;
            } else {
                this.nextStation = this.routePlanName.poll();
                // TODO: implement route assignment to next station
//                LeastCostPathCalculator.Path nextPath = this.routePlanPaths.get(this.nextStation);
                String fromTo = generateFromTo(this.currentStation, this.nextStation);
                LeastCostPathCalculator.Path nextPath = this.routePlanPaths.get(fromTo);
                if (nextPath != null) {
                    this.shortTrip = false;
                    this.setItineraryNodeIdList(nextPath.nodes);
                    this.nextNodeIndex = 1;
                    // create the list of distances to next nodes
                    this.distanceList = nextPath.links.stream()
                            .map(Link::getLength)
                            .collect(Collectors.toList());
                } else {
                    // use timer to calculate time to next station
                    this.shortTrip = true;
                }
            }
        }
    }

    /**
     * helper method to generate a from-to key to look up the shortest path
     * @param from station name
     * @param to station name
     * @return from->to
     */
    public String generateFromTo(String from, String to) {
        return new String(from + "->" + to);
    }

}