package EntityModule.Demand;

import lombok.Getter;
import lombok.Setter;

import java.util.*;

@Setter
@Getter
public class TravelRecord<Line, Station> {

    private Map<Line, Map<Station, Integer>> timeStampRecord;

    /**
     * only belongs to rail system, there will not be bus interchange time for now
     */
    private int interchangeTime;

    /**
     * total time spent on waiting for next bus/train
     */
    private int platformQueuingTime;

    /**
     * temp time tracker for the time joined platform queue
     */
    private int platformQueuingTracker;

    /**
     * total time spent on travelling onboard
     */
    private int onBoardTime;

    /**
     * temp time tracker for the time boarded
     */
    private int onBoardTimeTracker;

    public void addTimeStamp(Line line, Station station, Integer time) {
        if (!this.timeStampRecord.containsKey(line)) {
            this.timeStampRecord.put(line, new HashMap<>());
        }
        this.timeStampRecord.get(line).put(station, time);
    }

    public void incrementPlatformQueuingTime(int currentTime) {
        this.platformQueuingTime += currentTime - this.platformQueuingTracker;
    }

    public void incrementOnBoardTime(int currentTime) {
        this.onBoardTime += currentTime - this.onBoardTimeTracker;
    }

    @Override
    public String toString() {
        // Create a list to hold all records
        List<RecordEntry> records = new ArrayList<>();

        // Populate the list with records
        for (Map.Entry<Line, Map<Station, Integer>> lineEntry : timeStampRecord.entrySet()) {
            Line line = lineEntry.getKey();
            for (Map.Entry<Station, Integer> stationEntry : lineEntry.getValue().entrySet()) {
                Station station = stationEntry.getKey();
                Integer time = stationEntry.getValue();
                records.add(new RecordEntry(line, station, time));
            }
        }

        // Sort the list by time
        Collections.sort(records, new Comparator<RecordEntry>() {
            @Override
            public int compare(RecordEntry r1, RecordEntry r2) {
                return r1.time.compareTo(r2.time);
            }
        });

        // Build the string
        StringBuilder builder = new StringBuilder();
        builder.append("Passenger travel itinerary: ").append("\n");
        for (RecordEntry record : records) {
            builder.append("Line: ").append(record.line)
                    .append(", Station: ").append(record.station)
                    .append(", Time: ").append(record.time)
                    .append("\n");
        }

        builder.append("Passenger interchange time: ").append(interchangeTime).append("\n");
        builder.append("Platform queuing time: ").append(platformQueuingTime).append("\n");
        builder.append("On board time: ").append(onBoardTime).append("\n");

        return builder.toString();
    }

    // Helper class to hold individual records for sorting
    private static class RecordEntry<Line, Station> {
        Line line;
        Station station;
        Integer time;

        RecordEntry(Line line, Station station, Integer time) {
            this.line = line;
            this.station = station;
            this.time = time;
        }
    }

    public TravelRecord() {
        this.timeStampRecord = new HashMap<>();
    }

}
