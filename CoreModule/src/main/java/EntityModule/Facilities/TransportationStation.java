package EntityModule.Facilities;

import lombok.Getter;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.util.List;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/8/9 22:13
 */

@Setter
@Getter
@SuperBuilder
public class TransportationStation {
    /**
     * id
     */
    private int stationId;

    /**
     * 目前等待乘客数量
     */
    private int currentWaitingPassengersNum;

    /**
     * 经度
     */
    private double lng;

    /**
     * 纬度
     */
    private double lat;
}
