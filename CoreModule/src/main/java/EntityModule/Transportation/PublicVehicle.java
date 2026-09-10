package EntityModule.Transportation;

import EntityModule.Facilities.TransportationStation;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/8/9 22:11
 */

@Getter
@Setter
public class PublicVehicle extends Vehicle {
    // TODO: update the design of PublicVehicle when implementing bus
//    /**
//     * 地铁/bus 路线-站点信息
//     */
//    private List<TransportationStation> transportationStations = new ArrayList<>();

    /**
     * 距离下一站距离（km）
     */
    private double distanceToNextStation = 0.0;

    /**
     * 距离下一站时间（s）
     */
    private double timeToNextStation = 0.0;

//    /**
//     * 当前站
//     */
//    private TransportationStation currentStation;
}
