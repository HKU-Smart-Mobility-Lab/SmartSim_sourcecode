package EntityModule.Transportation;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;

/**
 * 车辆状态
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/8/9 22:35
 */

@AllArgsConstructor
@Getter
public enum VehicleStatus {
    /**
     * delivery
     */
    DELIVERY(0),

    /**
     * pick up
     */
    PICKUP(1),

    /**
     * cruising
     */
    CRUISING(2),

    /**
     * empty
     */
    EMPTY(3),

    /**
     * offline
     */
    OFFLINE(4),

    /**
     * parking
     */
    PARKING(5),

    /**
     * charging
     */
    CHARGING(6);

    private final int value;

    public int getValue() {
        return value;
    }

    public static VehicleStatus fromInt(int value) {
        for (VehicleStatus status : VehicleStatus.values()) {
            if (status.getValue() == value) {
                return status;
            }
        }
        throw new IllegalArgumentException("Invalid VehicleStatus value: " + value);
    }
}
