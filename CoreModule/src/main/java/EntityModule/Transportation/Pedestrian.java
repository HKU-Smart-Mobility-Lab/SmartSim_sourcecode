package EntityModule.Transportation;

import lombok.Getter;
import lombok.Setter;

/**
 * The type Passenger.
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023 /4/22 17:21
 */

@Setter
@Getter
public class Pedestrian {

    /**
     * id
     */
    private int id = 0;

    /**
     * 区域id
     */
    private int regionId = 0;

    /**
     * 速度
     */
    private double speed = 0.0;

    /**
     * 经度
     */
    private double lng = 0.0;

    /**
     * 纬度
     */
    private double lat = 0.0;

    /**
     * 目标经度
     */
    private double targetLng = 0.0;

    /**
     * 目标纬度
     */
    private double targetLat = 0.0;

}
