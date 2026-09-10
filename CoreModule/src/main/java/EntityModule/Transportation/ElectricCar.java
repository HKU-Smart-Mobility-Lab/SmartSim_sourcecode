package EntityModule.Transportation;

import lombok.Getter;
import lombok.Setter;

/**
 * 电动汽车
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/8/9 22:55
 */

@Setter
@Getter
public class ElectricCar extends Car {

    /**
     * 电池容量
     */
    private double energyVolume = 0.0;

    /**
     * 当前剩余电量
     */
    private double remainEnergy = 0.0;

}
