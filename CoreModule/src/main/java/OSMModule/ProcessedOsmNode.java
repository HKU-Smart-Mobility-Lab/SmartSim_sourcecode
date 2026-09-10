package OSMModule;

import org.matsim.api.core.v01.Coord;

import java.util.List;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/11/25 20:31
 */
public class ProcessedOsmNode {
    private final long id;
    private final List<ProcessedOsmWay> filteredReferencedWays;
    private final Coord coord;

    public ProcessedOsmNode(long id, List<ProcessedOsmWay> filteredReferencedWays, Coord coord) {
        this.id = id;
        this.filteredReferencedWays = filteredReferencedWays;
        this.coord = coord;
    }

    public long getId() {
        return this.id;
    }

    public List<ProcessedOsmWay> getFilteredReferencedWays() {
        return this.filteredReferencedWays;
    }

    public Coord getCoord() {
        return this.coord;
    }

    boolean isWayReferenced(long wayId) {
        return this.filteredReferencedWays.stream().anyMatch((way) -> {
            return way.getId() == wayId;
        });
    }

    boolean isIntersection() {
        return this.filteredReferencedWays.size() > 1;
    }
}
