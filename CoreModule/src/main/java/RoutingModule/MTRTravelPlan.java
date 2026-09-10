package RoutingModule;

import EntityModule.Facilities.LineCode;
import EntityModule.Facilities.StationCode;
import lombok.Getter;
import lombok.Setter;

import java.util.List;
import java.util.Queue;
import java.util.stream.Collectors;

@Getter
@Setter
public class MTRTravelPlan {
    private List<StationCode> stationSequence;
    private Queue<StationCode> interchangeSequence;
    private Queue<LineCode> lineSequence;
    private int totalDistance;
    private int totalTime;

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append("MTRTravelPlan{\n");
        sb.append("  Station Sequence: ").append(listToString(stationSequence)).append(",\n");
        sb.append("  Interchange Sequence: ").append(queueToString(interchangeSequence)).append(",\n");
        sb.append("  Line Sequence: ").append(queueToString(lineSequence)).append(",\n");
        sb.append("  Total Distance: ").append(totalDistance).append(" km,\n");
        sb.append("  Total Time: ").append(totalTime).append(" minutes\n");
        sb.append("}");
        return sb.toString();
    }

    // Helper method to convert List contents to String
    private <T> String listToString(List<T> list) {
        return list != null ? list.stream().map(Object::toString).collect(Collectors.joining(" -> ")) : "Empty";
    }

    // Helper method to convert Queue contents to String
    private <T> String queueToString(Queue<T> queue) {
        return queue.stream().map(Object::toString).reduce((s1, s2) -> s1 + " -> " + s2).orElse("Empty");
    }
}