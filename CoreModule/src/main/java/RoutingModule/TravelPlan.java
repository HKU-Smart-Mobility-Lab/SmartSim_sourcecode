package RoutingModule;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/8/30 21:07
 */

@Getter
@Setter
public class TravelPlan {

    List<Travel> travelPlan;

    List<Double> travelPrice;

    List<Integer> nodeId;

}
