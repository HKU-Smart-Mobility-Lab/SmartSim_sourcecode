package EntityModule.Facilities;

import lombok.Getter;
import lombok.Setter;
import org.matsim.api.core.v01.network.Node;

@Setter
@Getter
public class MTRStationExit {
    private StationCode stationCode;

    private String exitName;

    private Node exitNode;
}
