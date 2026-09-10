package EntityModule.Facilities;

import EntityModule.Demand.Passenger;
import EntityModule.Transportation.MTRTrain;
import com.google.common.util.concurrent.AtomicDouble;
import gnu.trove.map.hash.THashMap;
import jakarta.validation.constraints.Null;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.SuperBuilder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.*;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/8/9 22:08
 */

@Setter
@Getter
@SuperBuilder
public class MTRStation extends TransportationStation {

    /**
     * logger
     */
    private static final Logger logger = LogManager.getLogger(MTRStation.class);

    /**
     * passenger capacity of MTR station
     */
    private final int passengerCapacity;

    /**
     * name of the station
     */
    private StationCode stationCode;

    /**
     * lines that the station supports
     */
    private List<LineCode> lineCodeList;
    private Map<StationCode, MTRStation> mtrStations;
    /**
     * key is terminal station's code, value is the next station on that direction
     */
    private Map<StationCode, List<StationCode>> routeMap;

    /**
     * travel time to adjacent station
     */
    private Map<StationCode, Integer> adjacentStationETA;

    /**
     * queue for adjacent stations, instead of terminal stations
     * if a station is interchange station, then the key is at lease 2 * lineCodeList.length
     */
    private Map<StationCode, Queue<Passenger>> platformQueues; // TODO: if a station is interchange station,

    /**
     * passengers interchanging at this station. Maintaining a FIFO queue since everyone experiences same
     * interchange time in the same station, list removal will be slower
     */
    private Queue<Passenger> interchangingPassengers;

    /**
     * passengers that will exit this station after finished trip with MTR system
     */
    // TODO: exiting passengers should return to several exits
    private List<Passenger> exitingPassengers;

    private Map<LineCode, List<Passenger>> exitingPassengersMap;

    /**
     * list of exits
     */
    private Map<String, MTRStationExit> exits;

    /**
     * all day passenger amount counter for each second
     */
    private Map<Integer, Integer> enteredPassengersCount;

    /**
     * switch for whether logging entered passenger count
     */
    private final boolean logEnteredPassengersCount;

    /**
     * for each train that is still in boarding process, pass the train instance to the current station and execute
     * boarding. first unload passengers that needs to get off at current station, then load passengers to the train as
     * many as possible.
     * train instances can be passed in only if train is still qualified to board, so no need to check boarding status
     *
     * @param arrivedTrain train instance that is currently at this station and still qualified for boarding
     * @param currentTime current time
     */
    public void boardPassengers(MTRTrain arrivedTrain, Integer currentTime) {
        // First things first, train has arrived at a new station, update the station tracker of each passenger
        arrivedTrain.getPassengerOnBoard().forEach((stationCode, passengersList) ->
                passengersList.forEach(passenger -> {
                    passenger.setMtrCurrentStation(this.stationCode);
                    passenger.getMtrTravelRecord().addTimeStamp(arrivedTrain.getLine(), this.stationCode, currentTime);
                }));

        // 1. unload passengers from the train
        List<Passenger> gettingOffPassengers = arrivedTrain.unloadPassengers(this.stationCode);
        // split the passengers into interchanging and exiting, depending on if they have any interchange left
        if (gettingOffPassengers != null) {
            gettingOffPassengers.forEach(passenger -> {
                passenger.getMtrTravelRecord().incrementOnBoardTime(currentTime);
                // if current station is the terminal station of passenger, he/she will exit
                if (passenger.getMtrDestinationStation().equals(this.stationCode)) {
                    // TODO: in future versions, assign interchange time for each station and use config instead
                    // TODO: also, support multiple exits for a station instead of one exit

                    // TODO: if we went back to exitingPassengers list, uncomment this line
//                    this.exitingPassengers.add(passenger);
                    this.exitingPassengersMap.computeIfAbsent
                            (arrivedTrain.getLine(), k -> new ArrayList<>()).add(passenger);
                } else {
                    // if a passenger gets off at a station that is not the destination
                    // then he/she must be interchanging
                    passenger.setRemainingInterchangeWalkingTime(120);
                    this.interchangingPassengers.add(passenger);
                }
            });
        }

        // 2. if a train has not reached terminal station, it also performs loading
        if (arrivedTrain.getCurrentStation() != arrivedTrain.getTerminalStation()) {
            StationCode queueToBoard = arrivedTrain.getTerminalStation();
            // acquire the correct queue to dequeue
            Queue<Passenger> boardingQueue = this.platformQueues.get(queueToBoard);
            List<Passenger> boardingPassengerList = new ArrayList<>();
            // calculate how many passengers can be boarded for current train, board as much as possible
            int currentTrainCapacity = arrivedTrain.getCapacity() - arrivedTrain.getPassengerOnBoardSize();
            int availableBoardingCount = Math.min(currentTrainCapacity, boardingQueue.size());
            for (int i = 0; i < availableBoardingCount; i++) {
                Passenger passengerToBoard = boardingQueue.poll();
                passengerToBoard.getMtrTravelRecord().incrementPlatformQueuingTime(currentTime);
                passengerToBoard.getMtrTravelRecord().setOnBoardTimeTracker(currentTime);
                boardingPassengerList.add(passengerToBoard);
            }
            // load passengers to current train
            arrivedTrain.loadPassengers(boardingPassengerList);
        }
    }

    /**
     * helper method for finding the correct platform queue to insert a passenger. key should be the StationCode of a
     * terminal station on some direction.
     * @param nextTargetStation the station passenger will get off at, could be an interchange station.
     * @return the StationCode of the terminal station on the correct direction
     */
    private StationCode findPlatformQueueDirection(StationCode nextTargetStation) {

        StationCode queueStationCode = null;
        for (Map.Entry<StationCode, List<StationCode>> entry : this.routeMap.entrySet()) {
            List<StationCode> stationList = entry.getValue();
            if (stationList.contains(nextTargetStation)) {
                // Get the terminal station code in the list
                queueStationCode = stationList.get(stationList.size() - 1);
                break;
            }
        }
        if (queueStationCode != null) {
            return queueStationCode;
        } else {
            logger.error("Cannot find correct queue to insert passenger getting off at {} in station {}",
                    nextTargetStation, this.stationCode);
            return null;
        }
    }

    /**
     * called by MTRNetwork.passengerUpdate(). no matter passengers are new to the system or interchanged, caller will
     * merge them into one list and send as parameter. this function reads each passenger in the list and decides which
     * platform queue to insert the passenger for waiting trains.
     *
     * @param passengers list of passengers waiting to queue up for next train.
     */
    public void enterStation(List<Passenger> passengers, int currentTime) {
        // decide which queue to insert passengers
        passengers.forEach((passenger -> {
            Queue<StationCode> enterStationPlan = passenger.getMtrEnterStationQueue();
            // check which direction should the passenger enter
            StationCode nextTargetStation = enterStationPlan.isEmpty() ?
                    passenger.getMtrDestinationStation() : enterStationPlan.poll();
            StationCode queueStationCode = null;
            // use passenger's next target station (could be transfer or terminal), get the correct queue to insert
            if (nextTargetStation != null) {
                queueStationCode = findPlatformQueueDirection(nextTargetStation);
            }
            // If we found a queue, add the passenger to it
            try {
                this.platformQueues.get(queueStationCode).add(passenger);
                passenger.getMtrTravelRecord().setPlatformQueuingTracker(currentTime);
            } catch (NullPointerException e) {
                // TODO: delete this try catch after regenerated shortest path
                System.out.println();
            }
        }));

        if (this.logEnteredPassengersCount) {
            enteredPassengersCount.put(currentTime, platformQueues.values().stream().mapToInt(Queue::size).sum());
        }
    }

    /**
     * Called when updating passenger status, clearing leaving station container and get passengers leaving this station
     *
     * @return passengers that will leave this station
     */
    public Map<LineCode, List<Passenger>> leaveStation() {
//        List<Passenger> leavingPassengers = new ArrayList<>(this.exitingPassengers);
//        this.exitingPassengers.clear();
//        return leavingPassengers;

        Map<LineCode, List<Passenger>> leavingPassengerMap = (this.exitingPassengersMap != null) ?
                new HashMap<>(this.exitingPassengersMap) : new HashMap<>();
        this.exitingPassengersMap = new HashMap<>();
        return leavingPassengerMap;
    }

    /**
     * get the current waiting passenger count in this station
     *
     * @return current waiting passenger count
     */
    public int getCurrentWaitingPassengerCount() {
        return this.platformQueues.values().stream().mapToInt(Queue::size).sum();
    }
}
