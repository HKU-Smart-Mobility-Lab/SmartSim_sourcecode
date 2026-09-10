package EntityModule.Facilities;

import lombok.Getter;
import lombok.Setter;

/**
 * The type Toll.
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023 /4/22 17:22
 */

@Setter
@Getter
public class TollStation {
    /**
     * id（路网id）
     */
    private int id;

    /**
     * 价格
     */
    private double price;

}
