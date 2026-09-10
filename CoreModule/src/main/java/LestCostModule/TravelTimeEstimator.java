package LestCostModule;

import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.population.Person;
import org.matsim.core.router.util.TravelTime;
import org.matsim.vehicles.Vehicle;

/**
 * 最短距离
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2024/7/13 12:20
 */
public class TravelTimeEstimator implements TravelTime {
    @Override
    public double getLinkTravelTime(Link link, double time, Person person, Vehicle vehicle) {
        return link.getLength();
    }
}
