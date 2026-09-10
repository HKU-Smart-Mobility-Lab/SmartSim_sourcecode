package ServiceModule;

import MainFunction.Simulator;
import RoutingModule.MatchingValue;

import java.util.List;
import java.util.Map;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2024/1/27 12:38
 */
public interface ITransStatusUpdate {

    public int carStatusUpdate(Simulator simulator, List<List<Integer>> res, List<Integer> failMatch, int passengerId, int carId);
}
