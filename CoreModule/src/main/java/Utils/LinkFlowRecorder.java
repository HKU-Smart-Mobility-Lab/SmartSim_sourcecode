package Utils;

import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Node;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Thread-safe, sparse aggregation of directed-link crossing events by hour and vehicle class.
 */
public final class LinkFlowRecorder {

    private static final long SECONDS_PER_HOUR = 3600L;
    private static final String ORIGINAL_WAY_ATTRIBUTE = "origid";
    private static final int COMMON_HOUR_COUNT = 24 * 7;
    private static final Long[] COMMON_HOUR_START_KEYS = commonHourStartKeys();

    /*
     * Link metadata is deliberately separated from the counters. A resolved link is normally
     * crossed millions of times, but its identifiers and coordinates never change during a run.
     * Keeping one bucket per MATSim link id therefore avoids rebuilding both metadata and a wide
     * aggregate key for every crossing.
     */
    private final ConcurrentMap<Id<Link>, ResolvedLinkFlow> resolvedRecords = new ConcurrentHashMap<>();
    private final ConcurrentMap<UnresolvedMetadata, UnresolvedLinkFlow> unresolvedRecords =
            new ConcurrentHashMap<>();

    /** Records one resolved directed-link crossing. */
    public void recordCrossing(double eventTimeSeconds, Link link, String vehicleClass) {
        validateEventTime(eventTimeSeconds);
        Objects.requireNonNull(link, "link must not be null");
        String normalizedVehicleClass = requireText(vehicleClass, "vehicleClass");
        Id<Link> linkId = Objects.requireNonNull(link.getId(), "link.id must not be null");

        ResolvedLinkFlow linkFlow = resolvedRecords.get(linkId);
        if (linkFlow == null) {
            ResolvedLinkFlow candidate = new ResolvedLinkFlow(LinkMetadata.from(link));
            ResolvedLinkFlow existing = resolvedRecords.putIfAbsent(linkId, candidate);
            linkFlow = existing == null ? candidate : existing;
        }
        linkFlow.increment(hourStart(eventTimeSeconds), normalizedVehicleClass);
    }

    /**
     * Records a crossing whose MATSim link could not be resolved.
     * Known endpoint identifiers are retained in the CSV for diagnosis.
     */
    public void recordUnresolved(double eventTimeSeconds,
                                 String fromNodeId,
                                 String toNodeId,
                                 String vehicleClass) {
        String normalizedFrom = nullToEmpty(fromNodeId);
        String normalizedTo = nullToEmpty(toNodeId);
        recordUnresolved(eventTimeSeconds, normalizedFrom, normalizedTo,
                direction(normalizedFrom, normalizedTo), vehicleClass);
    }

    /** Records an unresolved crossing with an explicit direction label. */
    public void recordUnresolved(double eventTimeSeconds,
                                 String fromNodeId,
                                 String toNodeId,
                                 String direction,
                                 String vehicleClass) {
        validateEventTime(eventTimeSeconds);
        String normalizedFrom = nullToEmpty(fromNodeId);
        String normalizedTo = nullToEmpty(toNodeId);
        String normalizedDirection = requireText(direction, "direction");
        String normalizedVehicleClass = requireText(vehicleClass, "vehicleClass");
        long hourStartSecond = hourStart(eventTimeSeconds);

        UnresolvedMetadata metadata = new UnresolvedMetadata(normalizedFrom, normalizedTo,
                normalizedDirection);
        UnresolvedLinkFlow linkFlow = unresolvedRecords.get(metadata);
        if (linkFlow == null) {
            UnresolvedLinkFlow candidate = new UnresolvedLinkFlow(metadata);
            UnresolvedLinkFlow existing = unresolvedRecords.putIfAbsent(metadata, candidate);
            linkFlow = existing == null ? candidate : existing;
        }
        linkFlow.increment(hourStartSecond, normalizedVehicleClass);
    }

    /** Removes all accumulated events, for example before starting another simulation run. */
    public void clear() {
        resolvedRecords.clear();
        unresolvedRecords.clear();
    }

    /** Number of aggregate rows, not the number of crossing events. */
    public int size() {
        int size = 0;
        for (ResolvedLinkFlow value : resolvedRecords.values()) {
            size += value.size();
        }
        for (UnresolvedLinkFlow value : unresolvedRecords.values()) {
            size += value.size();
        }
        return size;
    }

    /** Total number of resolved and unresolved crossing events. */
    public long getTotalCount() {
        long total = 0L;
        for (ResolvedLinkFlow value : resolvedRecords.values()) {
            total += value.getTotalCount();
        }
        for (UnresolvedLinkFlow value : unresolvedRecords.values()) {
            total += value.getTotalCount();
        }
        return total;
    }

    /** Returns an immutable, deterministic snapshot sorted by hour and link metadata. */
    public List<FlowRecord> snapshot() {
        List<FlowRecord> snapshot = new ArrayList<>();
        for (ResolvedLinkFlow value : resolvedRecords.values()) {
            value.addSnapshotRows(snapshot);
        }
        for (UnresolvedLinkFlow value : unresolvedRecords.values()) {
            value.addSnapshotRows(snapshot);
        }
        snapshot.sort(Comparator
                .comparingLong(FlowRecord::getHourStartSecond)
                .thenComparing(FlowRecord::getLinkId)
                .thenComparing(FlowRecord::getFromNodeId)
                .thenComparing(FlowRecord::getToNodeId)
                .thenComparing(FlowRecord::getDirection)
                .thenComparing(FlowRecord::getVehicleClass)
                .thenComparing(FlowRecord::isUnresolved));
        return Collections.unmodifiableList(snapshot);
    }

    /**
     * Writes a long-format UTF-8 CSV, replacing an existing file.
     */
    public void writeCsv(Path outputFile) throws IOException {
        Objects.requireNonNull(outputFile, "outputFile must not be null");
        Path absoluteOutput = outputFile.toAbsolutePath();
        Path parent = absoluteOutput.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        try (BufferedWriter writer = Files.newBufferedWriter(absoluteOutput, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE)) {
            writer.write("hour_start_second,hour_of_day,link_id,from_node_id,to_node_id,origid,"
                    + "link_x,link_y,from_x,from_y,to_x,to_y,direction,vehicle_class,count,unresolved");
            writer.newLine();
            for (FlowRecord record : snapshot()) {
                writer.write(toCsvRow(record));
                writer.newLine();
            }
        }
    }

    /** Direction label used by the default recorder API. */
    public static String direction(Link link) {
        Objects.requireNonNull(link, "link must not be null");
        return direction(link.getFromNode().getId().toString(), link.getToNode().getId().toString());
    }

    private static String direction(String fromNodeId, String toNodeId) {
        return nullToEmpty(fromNodeId) + "->" + nullToEmpty(toNodeId);
    }

    private static long hourStart(double eventTimeSeconds) {
        return ((long) Math.floor(eventTimeSeconds / SECONDS_PER_HOUR)) * SECONDS_PER_HOUR;
    }

    private static Long boxedHourStart(long hourStartSecond) {
        long hourIndex = hourStartSecond / SECONDS_PER_HOUR;
        if (hourIndex >= 0L && hourIndex < COMMON_HOUR_START_KEYS.length
                && hourIndex * SECONDS_PER_HOUR == hourStartSecond) {
            return COMMON_HOUR_START_KEYS[(int) hourIndex];
        }
        return Long.valueOf(hourStartSecond);
    }

    private static Long[] commonHourStartKeys() {
        Long[] keys = new Long[COMMON_HOUR_COUNT];
        for (int hour = 0; hour < keys.length; hour++) {
            keys[hour] = Long.valueOf(hour * SECONDS_PER_HOUR);
        }
        return keys;
    }

    private static void validateEventTime(double eventTimeSeconds) {
        if (Double.isNaN(eventTimeSeconds) || Double.isInfinite(eventTimeSeconds)
                || eventTimeSeconds < 0.0) {
            throw new IllegalArgumentException("eventTimeSeconds must be finite and non-negative");
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value.trim();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static Double x(Coord coord) {
        return coord == null ? null : coord.getX();
    }

    private static Double y(Coord coord) {
        return coord == null ? null : coord.getY();
    }

    private static String toCsvRow(FlowRecord record) {
        List<String> columns = new ArrayList<>();
        columns.add(Long.toString(record.getHourStartSecond()));
        columns.add(Integer.toString(record.getHourOfDay()));
        columns.add(record.getLinkId());
        columns.add(record.getFromNodeId());
        columns.add(record.getToNodeId());
        columns.add(record.getOriginalWayId());
        columns.add(number(record.getLinkX()));
        columns.add(number(record.getLinkY()));
        columns.add(number(record.getFromX()));
        columns.add(number(record.getFromY()));
        columns.add(number(record.getToX()));
        columns.add(number(record.getToY()));
        columns.add(record.getDirection());
        columns.add(record.getVehicleClass());
        columns.add(Long.toString(record.getCount()));
        columns.add(Boolean.toString(record.isUnresolved()));

        StringBuilder row = new StringBuilder();
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                row.append(',');
            }
            row.append(csv(columns.get(i)));
        }
        return row.toString();
    }

    private static String number(Double value) {
        return value == null ? "" : Double.toString(value);
    }

    private static String csv(String value) {
        String safe = value == null ? "" : value;
        if (safe.indexOf(',') >= 0 || safe.indexOf('"') >= 0
                || safe.indexOf('\n') >= 0 || safe.indexOf('\r') >= 0) {
            return '"' + safe.replace("\"", "\"\"") + '"';
        }
        return safe;
    }

    private static final class LinkMetadata {
        private final String linkId;
        private final String fromNodeId;
        private final String toNodeId;
        private final String originalWayId;
        private final Double linkX;
        private final Double linkY;
        private final Double fromX;
        private final Double fromY;
        private final Double toX;
        private final Double toY;
        private final String direction;

        private LinkMetadata(String linkId, String fromNodeId, String toNodeId, String originalWayId,
                             Double linkX, Double linkY, Double fromX, Double fromY,
                             Double toX, Double toY, String direction) {
            this.linkId = linkId;
            this.fromNodeId = fromNodeId;
            this.toNodeId = toNodeId;
            this.originalWayId = originalWayId;
            this.linkX = linkX;
            this.linkY = linkY;
            this.fromX = fromX;
            this.fromY = fromY;
            this.toX = toX;
            this.toY = toY;
            this.direction = direction;
        }

        private static LinkMetadata from(Link link) {
            Node fromNode = Objects.requireNonNull(link.getFromNode(), "link.fromNode must not be null");
            Node toNode = Objects.requireNonNull(link.getToNode(), "link.toNode must not be null");
            String fromNodeId = fromNode.getId().toString();
            String toNodeId = toNode.getId().toString();
            Object originalWay = link.getAttributes().getAttribute(ORIGINAL_WAY_ATTRIBUTE);
            Coord linkCoord = link.getCoord();
            Coord fromCoord = fromNode.getCoord();
            Coord toCoord = toNode.getCoord();
            return new LinkMetadata(link.getId().toString(), fromNodeId, toNodeId,
                    originalWay == null ? "" : originalWay.toString(),
                    x(linkCoord), y(linkCoord), x(fromCoord), y(fromCoord), x(toCoord), y(toCoord),
                    direction(fromNodeId, toNodeId));
        }
    }

    private static final class UnresolvedMetadata {
        private final String fromNodeId;
        private final String toNodeId;
        private final String direction;

        private UnresolvedMetadata(String fromNodeId, String toNodeId, String direction) {
            this.fromNodeId = fromNodeId;
            this.toNodeId = toNodeId;
            this.direction = direction;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof UnresolvedMetadata)) {
                return false;
            }
            UnresolvedMetadata that = (UnresolvedMetadata) other;
            return fromNodeId.equals(that.fromNodeId)
                    && toNodeId.equals(that.toNodeId)
                    && direction.equals(that.direction);
        }

        @Override
        public int hashCode() {
            int result = fromNodeId.hashCode();
            result = 31 * result + toNodeId.hashCode();
            return 31 * result + direction.hashCode();
        }
    }

    private static final class CounterMatrix {
        private final ConcurrentMap<String, VehicleClassCounters> byVehicleClass =
                new ConcurrentHashMap<>();

        private void increment(long hourStartSecond, String vehicleClass) {
            VehicleClassCounters counters = byVehicleClass.get(vehicleClass);
            if (counters == null) {
                VehicleClassCounters candidate = new VehicleClassCounters(vehicleClass);
                VehicleClassCounters existing = byVehicleClass.putIfAbsent(vehicleClass, candidate);
                counters = existing == null ? candidate : existing;
            }
            counters.increment(hourStartSecond);
        }

        private int size() {
            int size = 0;
            for (VehicleClassCounters counters : byVehicleClass.values()) {
                size += counters.hourlyCounts.size();
            }
            return size;
        }

        private long getTotalCount() {
            long total = 0L;
            for (VehicleClassCounters counters : byVehicleClass.values()) {
                for (LongAdder count : counters.hourlyCounts.values()) {
                    total += count.sum();
                }
            }
            return total;
        }
    }

    private static final class VehicleClassCounters {
        private final String vehicleClass;
        private final ConcurrentMap<Long, LongAdder> hourlyCounts = new ConcurrentHashMap<>();

        private VehicleClassCounters(String vehicleClass) {
            this.vehicleClass = vehicleClass;
        }

        private void increment(long hourStartSecond) {
            Long hourKey = boxedHourStart(hourStartSecond);
            LongAdder count = hourlyCounts.get(hourKey);
            if (count == null) {
                LongAdder candidate = new LongAdder();
                LongAdder existing = hourlyCounts.putIfAbsent(hourKey, candidate);
                count = existing == null ? candidate : existing;
            }
            count.increment();
        }
    }

    private static final class ResolvedLinkFlow {
        private final LinkMetadata metadata;
        private final CounterMatrix counters = new CounterMatrix();

        private ResolvedLinkFlow(LinkMetadata metadata) {
            this.metadata = metadata;
        }

        private void increment(long hourStartSecond, String vehicleClass) {
            counters.increment(hourStartSecond, vehicleClass);
        }

        private int size() {
            return counters.size();
        }

        private long getTotalCount() {
            return counters.getTotalCount();
        }

        private void addSnapshotRows(List<FlowRecord> snapshot) {
            for (VehicleClassCounters classCounters : counters.byVehicleClass.values()) {
                for (java.util.Map.Entry<Long, LongAdder> hour : classCounters.hourlyCounts.entrySet()) {
                    snapshot.add(new FlowRecord(hour.getKey(), metadata,
                            classCounters.vehicleClass, hour.getValue().sum()));
                }
            }
        }
    }

    private static final class UnresolvedLinkFlow {
        private final UnresolvedMetadata metadata;
        private final CounterMatrix counters = new CounterMatrix();

        private UnresolvedLinkFlow(UnresolvedMetadata metadata) {
            this.metadata = metadata;
        }

        private void increment(long hourStartSecond, String vehicleClass) {
            counters.increment(hourStartSecond, vehicleClass);
        }

        private int size() {
            return counters.size();
        }

        private long getTotalCount() {
            return counters.getTotalCount();
        }

        private void addSnapshotRows(List<FlowRecord> snapshot) {
            for (VehicleClassCounters classCounters : counters.byVehicleClass.values()) {
                for (java.util.Map.Entry<Long, LongAdder> hour : classCounters.hourlyCounts.entrySet()) {
                    snapshot.add(new FlowRecord(hour.getKey(), metadata,
                            classCounters.vehicleClass, hour.getValue().sum()));
                }
            }
        }
    }

    /** Immutable aggregate row returned by {@link #snapshot()}. */
    public static final class FlowRecord {
        private final long hourStartSecond;
        private final String linkId;
        private final String fromNodeId;
        private final String toNodeId;
        private final String originalWayId;
        private final Double linkX;
        private final Double linkY;
        private final Double fromX;
        private final Double fromY;
        private final Double toX;
        private final Double toY;
        private final String direction;
        private final String vehicleClass;
        private final long count;
        private final boolean unresolved;

        private FlowRecord(long hourStartSecond, LinkMetadata metadata,
                           String vehicleClass, long count) {
            this.hourStartSecond = hourStartSecond;
            this.linkId = metadata.linkId;
            this.fromNodeId = metadata.fromNodeId;
            this.toNodeId = metadata.toNodeId;
            this.originalWayId = metadata.originalWayId;
            this.linkX = metadata.linkX;
            this.linkY = metadata.linkY;
            this.fromX = metadata.fromX;
            this.fromY = metadata.fromY;
            this.toX = metadata.toX;
            this.toY = metadata.toY;
            this.direction = metadata.direction;
            this.vehicleClass = vehicleClass;
            this.count = count;
            this.unresolved = false;
        }

        private FlowRecord(long hourStartSecond, UnresolvedMetadata metadata,
                           String vehicleClass, long count) {
            this.hourStartSecond = hourStartSecond;
            this.linkId = "";
            this.fromNodeId = metadata.fromNodeId;
            this.toNodeId = metadata.toNodeId;
            this.originalWayId = "";
            this.linkX = null;
            this.linkY = null;
            this.fromX = null;
            this.fromY = null;
            this.toX = null;
            this.toY = null;
            this.direction = metadata.direction;
            this.vehicleClass = vehicleClass;
            this.count = count;
            this.unresolved = true;
        }

        public long getHourStartSecond() {
            return hourStartSecond;
        }

        public int getHourOfDay() {
            return (int) Math.floorMod(hourStartSecond / SECONDS_PER_HOUR, 24L);
        }

        public String getLinkId() {
            return linkId;
        }

        public String getFromNodeId() {
            return fromNodeId;
        }

        public String getToNodeId() {
            return toNodeId;
        }

        public String getOriginalWayId() {
            return originalWayId;
        }

        public Double getLinkX() {
            return linkX;
        }

        public Double getLinkY() {
            return linkY;
        }

        public Double getFromX() {
            return fromX;
        }

        public Double getFromY() {
            return fromY;
        }

        public Double getToX() {
            return toX;
        }

        public Double getToY() {
            return toY;
        }

        public String getDirection() {
            return direction;
        }

        public String getVehicleClass() {
            return vehicleClass;
        }

        public long getCount() {
            return count;
        }

        public boolean isUnresolved() {
            return unresolved;
        }
    }
}
