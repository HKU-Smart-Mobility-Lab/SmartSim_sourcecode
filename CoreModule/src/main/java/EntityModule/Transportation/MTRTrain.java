package EntityModule.Transportation;

import EntityModule.Demand.Passenger;
import EntityModule.Facilities.LineCode;
import EntityModule.Facilities.MTRStation;
import EntityModule.Facilities.StationCode;
import lombok.Getter;
import lombok.Setter;

import java.util.*;

/**
 * The type Mtr.
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023 /4/22 17:21
 */

@Setter
@Getter
public class MTRTrain extends PublicVehicle {
    /**
     * passenger capacity of a train
     */
    private final int capacity = 3750; // 3750 for 12 car train. 2845 for 9 car train.

    /**
     * number of passenger on board
     */
    private int passengerOnBoardSize = 0;

    /**
     * route plan of the current train
     */
    private LinkedList<StationCode> routePlan;

    /**
     * line code of the current train
     */
    private LineCode line;

    /**
     * origin station
     */
    private StationCode originStation;

    /**
     * terminal station
     */
    private StationCode terminalStation;

    /**
     * current station
     */
    private StationCode currentStation;

    /**
     * next station
     */
    private StationCode nextStation;

    /**
     * ETA to next station
     */
    private int ETA;

    /**
     * boarding time needed for each train
     */
    private final int boardingTime = 30;

    /**
     * remaining boarding time of each train
     */
    private int remainingBoardingTime = 30;

    /**
     * if the train has arrived at a station. if yes, it is qualified for board/unboard
     */
    private boolean boarding = false; // TODO: boarding should take about 30 secs after testing

    /**
     * train status, BOARDING/RUNNING/FINISHED
     */
    private PublicVehicleStatus status = PublicVehicleStatus.BOARDING;

    /**
     * A map of passengers that will get off at certain station
     */
    private Map<StationCode, List<Passenger>> passengerOnBoard;

    /**
     * current time
     */
    private int currentTime;

    // TODO: timeToNextStation is defined in PublicVehicle

    public MTRTrain(StationCode originStation, StationCode terminalStation) {
        this.originStation = originStation;
        this.terminalStation = terminalStation;
    }

    /**
     * given the current stopping station's StationCode, unload passengers that wiil get off at this station
     *
     * @param stationCode StationCode of the current station
     * @return List of passengers that get off the current train, including finished and interchanging passengers
     */
    public List<Passenger> unloadPassengers(StationCode stationCode) {
        // TODO: check passenger on board and unload the passengers of the current StationCode
        try {
            if (this.passengerOnBoard.containsKey(stationCode)) {
                // make sure there are still passengers getting off at current station
                // passengers get off and update onboard passenger number
                List<Passenger> passengersLeaving = this.passengerOnBoard.remove(stationCode);
                this.passengerOnBoardSize -= passengersLeaving.size();
                // TODO: delete this test print
//                if (!passengersLeaving.isEmpty()) {
//                    System.out.println("Passenger getting off at " + passengersLeaving.get(0).getMtrCurrentStation()
//                            +  " at " + this.currentTime);
//                }
                return passengersLeaving;
            } else {
                // the train has no passenger to unload
                return null;
            }
        } catch (NoSuchElementException e) {
            System.err.println(e.getMessage());
            return new ArrayList<>();
        }
    }

    /**
     * Loading passengers that board the current train, assigning them to correct position of a passenger tracker on
     * the current train according to each passenger's destination station on the current line
     *
     * @param boardingPassengers a List of passengers that boarding the current train
     */
    public void loadPassengers(List<Passenger> boardingPassengers) {
        // insert each passenger to corresponding bucket on board.
        boardingPassengers.forEach(passenger -> {
            StationCode targetStation = getStationCode(passenger);

            // If the map does not contain a list for this station, create a new list
            this.passengerOnBoard.computeIfAbsent(targetStation, k -> new ArrayList<>());

            // Add the passenger to the list for their target station
            this.passengerOnBoard.get(targetStation).add(passenger);
        });
        this.passengerOnBoardSize += boardingPassengers.size();
        // TODO: delete this test print
//        if (!boardingPassengers.isEmpty()) {
//            System.out.println("Passenger boarded train at " + this.currentStation +  " at " + this.currentTime);
//        }
    }

    /**
     * helper method to extract the correct target station for passenger. if passengers are able to board the train,
     * then he/she is able to move to the next interchange station. Thus, we can poll the interchangePlan queue
     *
     * @param passenger passenger instance
     * @return StationCode the station that user should travel to on current line
     */
    private StationCode getStationCode(Passenger passenger) {
        Queue<StationCode> interchangePlan = passenger.getMtrInterchangeStationQueue();
        StationCode targetStation;

        if (interchangePlan.isEmpty()) {
            // no need to transfer, get the last station of passenger and
            targetStation = passenger.getMtrDestinationStation();
        } else {
            // passenger should use the first element in the interchange as target station on current line

            targetStation = interchangePlan.poll();
        }
        return targetStation;
    }

    /**
     * helper method to switch boarding status and update train status besides timer countdown (deltaT kept elsewhere)
     *
     * @param boarding    the value of desired boarding status
     * @param mtrStations map of all stations kept in MTRNetwork, for looking up next station ETA
     */
    public void updateBoardingStatus(boolean boarding, Map<StationCode, MTRStation> mtrStations, int timeOffset) {
        if (boarding) { // switch back to boarding
            // train should be boarding passengers, stop counting ETA
            this.status = PublicVehicleStatus.BOARDING;
            this.boarding = true;
            // restore its boarding time to default
            this.remainingBoardingTime = this.boardingTime;
            this.remainingBoardingTime += timeOffset;
            // in case a deltaT is too long and passed the real time this train has stopped

        } else { // switch back to running
            // finish boarding
            if (this.nextStation == null) {
                this.status = PublicVehicleStatus.FINISHED;
                this.boarding = false;
            } else {
                this.boarding = false;
                this.status = PublicVehicleStatus.RUNNING;
                this.remainingBoardingTime = this.boardingTime;

                // this train has arrived at its next station. right now,
                // its current station should be the same as next station
                this.currentStation = this.nextStation;

                // train is bound for next station, so update next station
                if (this.routePlan.isEmpty()) {
                    // train does not have next station, and this train will be garbage collected
                    this.nextStation = null;
                } else {
                    // train has next station, also update ETA
                    this.nextStation = this.routePlan.poll();
                    this.ETA = mtrStations
                            .get(this.currentStation) // use the current station
                            .getAdjacentStationETA() // to get the ETA to all adjacent stations
                            .get(this.nextStation);
                    // in case a deltaT is too long and passed the real time this train ran after launched
                    this.ETA += timeOffset;
                }
            }
        }
    }

    /**
     * helper method to print passengers on board
     */
    public void printPassengersOnBoard() {
        this.passengerOnBoard.forEach((stationCode, passengers) ->
                System.out.println("Passengers bound for " + stationCode + passengers.size()));
    }
}
