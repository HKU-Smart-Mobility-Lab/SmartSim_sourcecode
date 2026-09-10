package RoutingModule;

import lombok.AllArgsConstructor;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/8/30 21:10
 */
@AllArgsConstructor
public enum Travel {
    TAXI("taxi"),

    BUS("bus"),

    MTR("mtr"),

    PRIVATE("private");

    private final String travelPlan;

}
