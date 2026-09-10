package Utils;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2024/3/22 21:50
 */
public enum TaxiModuleTimeEnum {
    CRUISING_MODULE(0.0),

    MATCHING_MODULE(0.0),

    SHORTEST_PATH_MODULE(0.0),

    STATUS_UPDATE_MODULE(0.0),

    SPEED_UPDATE_MODULE(0.0);

    public void setTime(double time) {
        this.time = time;
    }

    private double time;

    TaxiModuleTimeEnum(double v) {
    }

    public double getTime() {
        return time;
    }
}
