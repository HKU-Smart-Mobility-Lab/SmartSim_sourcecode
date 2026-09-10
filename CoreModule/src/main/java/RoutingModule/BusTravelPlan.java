package RoutingModule;


import lombok.Getter;
import lombok.Setter;

import java.util.List;
import java.util.Queue;
import com.fasterxml.jackson.annotation.JsonProperty;

@Setter
@Getter
public class BusTravelPlan {
    @JsonProperty("from_to")
    private String from_to;
    @JsonProperty("path")
    private List<String> stationSequence;
    @JsonProperty("source")
    private String originStation;
    @JsonProperty("target")
    private String destinationStation;
    @JsonProperty("routes")
    private Queue<List<String>> routeSequence;

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("BusTravelPlan{");
        sb.append("originStation='").append(originStation).append('\'');
        sb.append(", destinationStation='").append(destinationStation).append('\'');
        sb.append(", stationSequence=").append(stationSequence);
        sb.append(", routeSequence=").append(routeSequence);
        sb.append('}');
        return sb.toString();
    }

}
