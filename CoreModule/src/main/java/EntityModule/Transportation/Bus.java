package EntityModule.Transportation;

import EntityModule.Demand.Passenger;
import Utils.SimUtil;
import Utils.VehicleMovement;
import lombok.Getter;
import lombok.Setter;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.springframework.util.CollectionUtils;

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
public class Bus extends PublicVehicle{

    /**
     * the start time of bus instance
     */
    private int startTime;

    /**
     * the default speed of bus instance
     */
    private final double DEFAULT_SPEED = 10;

    /**
     * the default passenger capacity of a bus
     */
    private final int capacity = 135;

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

    public Bus (String originStation, String terminalStation, LinkedList<String> routePlanName,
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
    public void moveBus(int deltaT){
        moveBus(deltaT, 0);
    }

    public void moveBus(int deltaT, int stepStartTime) {
        if (this.status != PublicVehicleStatus.RUNNING) {
            return;
        }
        if (this.shortTrip) {
            int remainingBeforeStep = this.remainingShortTripTime;
            this.remainingShortTripTime -= deltaT;
            if (remainingShortTripTime <= 0) {
                double arrivalTime = stepStartTime + Math.max(0, remainingBeforeStep);
                SimUtil.recordUnresolvedLinkCrossing(
                        arrivalTime, this.currentStation, this.nextStation, "bus");
                this.remainingShortTripTime = 0;
                this.status = PublicVehicleStatus.BOARDING;
            }
            return;
        }

        List<Link> pathLinks = this.getItineraryLinkList();
        List<Node> pathNodes = this.getItineraryNodeIdList();
        if (pathLinks == null || pathNodes == null || pathLinks.isEmpty()
                || pathNodes.size() != pathLinks.size() + 1) {
            this.status = PublicVehicleStatus.BOARDING;
            this.timeToNextNode = 0.0;
            return;
        }

        double speed = this.getSpeed() > 0 ? this.getSpeed() : DEFAULT_SPEED;
        double remaining = this.timeToNextNode;
        if (remaining <= 0.0 && this.nextNodeIndex <= pathLinks.size()) {
            remaining = pathLinks.get(this.nextNodeIndex - 1).getLength() / speed;
        }
        VehicleMovement.StepResult movement = VehicleMovement.advance(pathLinks,
                this.nextNodeIndex, remaining, speed, stepStartTime, deltaT);
        SimUtil.recordLinkCrossings(movement, "bus");

        this.nextNodeIndex = movement.getNextNodeIndex();
        this.timeToNextNode = movement.getRemainingTimeToNextNodeSeconds();
        int reachedNodeIndex = Math.min(this.nextNodeIndex - 1, pathNodes.size() - 1);
        Node reachedNode = pathNodes.get(reachedNodeIndex);
        this.setCurrentNode(reachedNode);
        this.setLat(reachedNode.getCoord().getY());
        this.setLng(reachedNode.getCoord().getX());

        if (movement.isComplete()) {
            this.setCurrentLink(pathLinks.get(pathLinks.size() - 1));
            this.status = PublicVehicleStatus.BOARDING;
        } else {
            this.setCurrentLink(pathLinks.get(this.nextNodeIndex - 1));
        }
    }

    /**
     * Only called if the bus is currently at boarding state. Load the network node list plan to next station, and
     * switch to FINISHED if bus has reached terminal station.
     */
    public void prepareBus() {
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
                    this.setItineraryNodeIdList(new ArrayList<>(nextPath.nodes));
                    this.setItineraryLinkList(new ArrayList<>(nextPath.links));
                    this.nextNodeIndex = 1;
                    // create the list of distances to next nodes
                    this.distanceList = nextPath.links.stream()
                            .map(Link::getLength)
                            .collect(Collectors.toList());
                    if (!nextPath.nodes.isEmpty()) {
                        this.setCurrentNode(nextPath.nodes.get(0));
                        this.setLng(nextPath.nodes.get(0).getCoord().getX());
                        this.setLat(nextPath.nodes.get(0).getCoord().getY());
                    }
                    if (!nextPath.links.isEmpty()) {
                        this.setCurrentLink(nextPath.links.get(0));
                        double speed = this.getSpeed() > 0 ? this.getSpeed() : DEFAULT_SPEED;
                        this.setTimeToNextNode(nextPath.links.get(0).getLength() / speed);
                    } else {
                        this.status = PublicVehicleStatus.BOARDING;
                        this.setTimeToNextNode(0);
                    }
                } else {
                    // use timer to calculate time to next station
                    this.shortTrip = true;
                    this.remainingShortTripTime = this.shortTripTime;
                    this.setCurrentLink(null);
                    this.setItineraryLinkList(new ArrayList<>());
                    this.setItineraryNodeIdList(new ArrayList<>());
                    this.setTimeToNextNode(0.0);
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
