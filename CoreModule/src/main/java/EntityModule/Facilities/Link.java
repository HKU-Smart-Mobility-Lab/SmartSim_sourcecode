package EntityModule.Facilities;

import lombok.Getter;
import lombok.Setter;

/**
 * The type Link.
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023 /4/22 17:22
 */

@Setter
@Getter
public class Link {
    /**
     * id（路网id）
     */
    private int id;

    /**
     * 车流量
     */
    private int carFlow;

}
