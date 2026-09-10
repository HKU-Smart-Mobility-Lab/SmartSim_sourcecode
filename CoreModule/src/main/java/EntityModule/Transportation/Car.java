package EntityModule.Transportation;

import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

import java.util.ArrayList;
import java.util.List;

/**
 * 车
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/8/9 22:19
 */

@Setter
@Getter
@ToString(callSuper = true)
public class Car extends Vehicle{
    /**
     * vehicle status
     */
    private VehicleStatus vehicleStatus;

    /**
     * distance to next node
     */
    private double distanceToNextNode = 0.0;

    /**
     * time to next node
     */
    private double timeToNextNode = 0.0;

    /**
     * time to next nodes
     */
    private List<Double> timeToNextNodes = new ArrayList<>();

    /**
     * all nodes distance
     */
    private List<Double> distanceList = new ArrayList<>();

    /**
     * status list
     */
    private List<VehicleStatus> statusList = new ArrayList<>();

    /**
     * each network node, passenger ids in vehicle
     */
    private List<Long> passengerIdList = new ArrayList<>();

    /**
     * next node index
     */
    private int nextNodeIndex = 1;

    /**
     * vehicle start working time
     */
    private int startTime = 0;

    /**
     * vehicle end working time
     */
    private int endTime = 0;

    /**
     * vehicle remaining delivery time
     */
    private double remainingTime = 0;

    /**
     * vehicle latest cruising time
     */
    private int cruisingTime = 0;

    /**
     * vehicle current passenger id
     */
    private int currentPassengerId = Integer.MIN_VALUE;

    /**
     * vehicle current passenger waiting time
     */
    private int currentPassengerWaitingTime = 0;

    /**
     * Whether positive simulation time has already been spent on currentLink.
     * This distinguishes a physically entered link from a cruising route that
     * was assigned immediately before matching in the same simulation step.
     */
    private boolean currentLinkProgressed = false;

}
