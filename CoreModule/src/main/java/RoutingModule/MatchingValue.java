package RoutingModule;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2024/1/27 12:49
 */

@Getter
@Setter
@AllArgsConstructor
public class MatchingValue {
    private TravelPlan travelPlan;
    private int carId;
}
