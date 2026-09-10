package EntityModule.Transportation;

import lombok.AllArgsConstructor;
import lombok.Getter;

@AllArgsConstructor
@Getter
public enum PublicVehicleStatus {
    /**
     * Finished all service, waiting to be destroyed
     */
    FINISHED(0),

    /**
     * Boarding passengers
     */
    BOARDING(1),

    /**
     * Delivering passengers
     */
    RUNNING(2);

    private final int value;

    public int getValue() {
        return value;
    }

    public static PublicVehicleStatus fromInt(int value) {
        for (PublicVehicleStatus status : PublicVehicleStatus.values()) {
            if (status.getValue() == value) {
                return status;
            }
        }
        throw new IllegalArgumentException("Invalid VehicleStatus value: " + value);
    }
}
