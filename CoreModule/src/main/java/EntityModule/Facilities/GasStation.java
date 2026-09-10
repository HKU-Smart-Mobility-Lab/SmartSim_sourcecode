package EntityModule.Facilities;

import lombok.Getter;
import lombok.Setter;

/**
 * 加油站
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023 /4/22 17:22
 */

@Setter
@Getter
public class GasStation {

    /**
     * id
     */
    private int id;

    /**
     * 区域id
     */
    private int regionId;

    /**
     * 汽车等待数量
     */
    private int carWaitingNum;

    /**
     * 经度
     */
    private double lng;

    /**
     * 纬度
     */
    private double lat;
}
