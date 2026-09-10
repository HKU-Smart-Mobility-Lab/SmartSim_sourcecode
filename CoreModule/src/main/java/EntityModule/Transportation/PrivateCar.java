package EntityModule.Transportation;

import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

import java.util.ArrayList;
import java.util.List;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2024/1/27 12:25
 */

@Setter
@Getter
@ToString
public class PrivateCar extends Vehicle{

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

}
