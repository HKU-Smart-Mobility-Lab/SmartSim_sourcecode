package Utils;

import EntityModule.Demand.Passenger;
import EntityModule.Transportation.Car;
import EntityModule.Transportation.VehicleStatus;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Thread-safe recorder for taxi order outcomes and vehicle-state exposure.
 *
 * <p>An order must be recorded as arrived before it can be matched or timed
 * out. Repeating the same event is idempotent; conflicting terminal events are
 * rejected. Callers choose the reporting cohort by deciding which arrivals to
 * send to this recorder.</p>
 *
 * <p>Vehicle states are accumulated as vehicle-seconds. PARKING and CHARGING
 * are grouped with OFFLINE because they are outside the online denominator.
 * A summary or CSV should normally be requested after simulation updates have
 * completed.</p>
 */
public final class TaxiKpiRecorder {

    public static final long HOUR_SECONDS = 3600L;

    private final ConcurrentMap<Long, OrderRecord> orders = new ConcurrentHashMap<>();
    /* Event calls may run concurrently; a snapshot excludes event mutations. */
    private final ReentrantReadWriteLock orderGuard = new ReentrantReadWriteLock();

    private final Map<TaxiVehicleState, LongAdder> vehicleSeconds =
            new EnumMap<>(TaxiVehicleState.class);
    /* State additions may run concurrently; a state snapshot is consistent. */
    private final ReentrantReadWriteLock vehicleGuard = new ReentrantReadWriteLock();

    public TaxiKpiRecorder() {
        for (TaxiVehicleState state : TaxiVehicleState.values()) {
            vehicleSeconds.put(state, new LongAdder());
        }
    }

    /**
     * Records an order entering the selected reporting cohort.
     *
     * @return true for a new arrival, false for an identical repeated call
     */
    public boolean recordArrival(long orderId, long requestTimeSeconds) {
        requireNonNegativeTime(requestTimeSeconds, "requestTimeSeconds");
        AtomicBoolean created = new AtomicBoolean(false);
        orderGuard.readLock().lock();
        try {
            orders.compute(orderId, (id, existing) -> {
                if (existing == null) {
                    created.set(true);
                    return OrderRecord.arrived(orderId, requestTimeSeconds);
                }
                if (existing.requestTimeSeconds == requestTimeSeconds) {
                    return existing;
                }
                throw new IllegalStateException(
                        "Order " + orderId + " was already recorded with request time "
                                + existing.requestTimeSeconds);
            });
        } finally {
            orderGuard.readLock().unlock();
        }
        return created.get();
    }

    public boolean recordArrival(Passenger passenger) {
        Objects.requireNonNull(passenger, "passenger");
        return recordArrival(passenger.getOrderId(), passenger.getStartTime());
    }

    public void recordArrivals(Iterable<? extends Passenger> passengers) {
        Objects.requireNonNull(passengers, "passengers");
        for (Passenger passenger : passengers) {
            recordArrival(passenger);
        }
    }

    /**
     * Records a successful assignment. The resulting wait is request-to-match,
     * not request-to-pickup.
     *
     * @return true for a new match, false for an identical repeated call
     */
    public boolean recordMatched(long orderId, long matchTimeSeconds) {
        return recordTerminalEvent(orderId, matchTimeSeconds, OrderOutcome.MATCHED);
    }

    public boolean recordMatched(Passenger passenger, long matchTimeSeconds) {
        Objects.requireNonNull(passenger, "passenger");
        recordArrival(passenger);
        return recordMatched(passenger.getOrderId(), matchTimeSeconds);
    }

    /**
     * Records the instant at which a matched passenger is actually picked up.
     * The event time may contain a sub-step fraction because it is derived from
     * the exact link-crossing time. An order must already have been matched.
     *
     * @return true for a new pickup, false for an identical repeated call
     */
    public boolean recordPickedUp(long orderId, double pickupTimeSeconds) {
        requireNonNegativeFiniteTime(pickupTimeSeconds, "pickupTimeSeconds");
        AtomicBoolean changed = new AtomicBoolean(false);
        orderGuard.readLock().lock();
        try {
            orders.compute(orderId, (id, existing) -> {
                if (existing == null) {
                    throw new IllegalStateException(
                            "Order " + orderId + " must be recorded as arrived and matched first");
                }
                if (existing.outcome != OrderOutcome.MATCHED) {
                    throw new IllegalStateException(
                            "Order " + orderId + " must be matched before pickup");
                }
                if (pickupTimeSeconds < existing.terminalTimeSeconds) {
                    throw new IllegalArgumentException(
                            "Pickup precedes match time for order " + orderId);
                }
                if (existing.hasPickup()) {
                    if (Double.compare(existing.pickupTimeSeconds, pickupTimeSeconds) == 0) {
                        return existing;
                    }
                    throw new IllegalStateException(
                            "Order " + orderId + " already has pickup time "
                                    + existing.pickupTimeSeconds);
                }
                changed.set(true);
                return existing.withPickup(pickupTimeSeconds);
            });
        } finally {
            orderGuard.readLock().unlock();
        }
        return changed.get();
    }

    public boolean recordPickedUp(Passenger passenger, double pickupTimeSeconds) {
        Objects.requireNonNull(passenger, "passenger");
        return recordPickedUp(passenger.getOrderId(), pickupTimeSeconds);
    }

    /**
     * Records an order timing out while still unmatched.
     *
     * @return true for a new timeout, false for an identical repeated call
     */
    public boolean recordTimedOut(long orderId, long timeoutTimeSeconds) {
        return recordTerminalEvent(orderId, timeoutTimeSeconds, OrderOutcome.TIMED_OUT);
    }

    public boolean recordTimedOut(Passenger passenger, long timeoutTimeSeconds) {
        Objects.requireNonNull(passenger, "passenger");
        recordArrival(passenger);
        return recordTimedOut(passenger.getOrderId(), timeoutTimeSeconds);
    }

    private boolean recordTerminalEvent(long orderId, long eventTimeSeconds,
                                        OrderOutcome outcome) {
        requireNonNegativeTime(eventTimeSeconds, "eventTimeSeconds");
        AtomicBoolean changed = new AtomicBoolean(false);
        orderGuard.readLock().lock();
        try {
            orders.compute(orderId, (id, existing) -> {
                if (existing == null) {
                    throw new IllegalStateException(
                            "Order " + orderId + " must be recorded as arrived first");
                }
                if (eventTimeSeconds < existing.requestTimeSeconds) {
                    throw new IllegalArgumentException(
                            "Terminal event precedes request time for order " + orderId);
                }
                if (existing.outcome == OrderOutcome.PENDING) {
                    changed.set(true);
                    return existing.withTerminal(outcome, eventTimeSeconds);
                }
                if (existing.outcome == outcome
                        && existing.terminalTimeSeconds == eventTimeSeconds) {
                    return existing;
                }
                throw new IllegalStateException(
                        "Order " + orderId + " already ended as " + existing.outcome);
            });
        } finally {
            orderGuard.readLock().unlock();
        }
        return changed.get();
    }

    /** Adds exposure for one taxi in one state. */
    public void recordVehicleState(VehicleStatus status, long durationSeconds) {
        TaxiVehicleState normalized = normalize(status);
        recordVehicleState(normalized, durationSeconds);
    }

    /** Adds exposure for one taxi in one normalized reporting state. */
    public void recordVehicleState(TaxiVehicleState state, long durationSeconds) {
        Objects.requireNonNull(state, "state");
        if (durationSeconds < 0L) {
            throw new IllegalArgumentException("durationSeconds must be non-negative");
        }
        if (durationSeconds == 0L) {
            return;
        }
        vehicleGuard.readLock().lock();
        try {
            vehicleSeconds.get(state).add(durationSeconds);
        } finally {
            vehicleGuard.readLock().unlock();
        }
    }

    /**
     * Convenience method for the Launcher: samples every taxi once and assigns
     * the supplied step duration to its current state.
     */
    public void recordVehicleSnapshot(Iterable<? extends Car> vehicles,
                                      long durationSeconds) {
        Objects.requireNonNull(vehicles, "vehicles");
        if (durationSeconds < 0L) {
            throw new IllegalArgumentException("durationSeconds must be non-negative");
        }
        long[] additions = new long[TaxiVehicleState.values().length];
        for (Car car : vehicles) {
            Objects.requireNonNull(car, "vehicle");
            additions[normalize(car.getVehicleStatus()).ordinal()] += durationSeconds;
        }
        vehicleGuard.readLock().lock();
        try {
            for (TaxiVehicleState state : TaxiVehicleState.values()) {
                long addition = additions[state.ordinal()];
                if (addition != 0L) {
                    vehicleSeconds.get(state).add(addition);
                }
            }
        } finally {
            vehicleGuard.readLock().unlock();
        }
    }

    public TaxiKpiSummary snapshot() {
        List<OrderRecord> orderSnapshot = snapshotOrders();
        EnumMap<TaxiVehicleState, Long> stateSnapshot = snapshotVehicleSeconds();
        return buildSummary(orderSnapshot, stateSnapshot);
    }

    /**
     * Produces contiguous hourly rows over [startSeconds, endSeconds). The last
     * row is shorter when the range is not an exact number of hours.
     */
    public List<HourlyTaxiKpi> hourlyMetrics(long startSeconds, long endSeconds) {
        requireNonNegativeTime(startSeconds, "startSeconds");
        if (endSeconds <= startSeconds) {
            throw new IllegalArgumentException("endSeconds must be greater than startSeconds");
        }
        List<OrderRecord> orderSnapshot = snapshotOrders();
        List<HourlyTaxiKpi> result = new ArrayList<>();
        for (long hourStart = startSeconds; hourStart < endSeconds; ) {
            long hourEnd = Math.min(endSeconds, hourStart + HOUR_SECONDS);
            result.add(buildHourly(orderSnapshot, hourStart, hourEnd));
            hourStart = hourEnd;
        }
        return Collections.unmodifiableList(result);
    }

    public void writeSummaryCsv(Path outputPath) throws IOException {
        Objects.requireNonNull(outputPath, "outputPath");
        createParentDirectories(outputPath);
        TaxiKpiSummary summary = snapshot();
        try (BufferedWriter writer = Files.newBufferedWriter(
                outputPath, StandardCharsets.UTF_8)) {
            writer.write("arrivals,matched,timed_out,pending,accounting_difference,"
                    + "picked_up,matched_not_yet_picked_up,"
                    + "matching_share_of_arrivals,timeout_share_of_arrivals,"
                    + "pending_share_of_arrivals,resolved_match_rate,"
                    + "matched_request_to_match_wait_mean_seconds,"
                    + "matched_request_to_match_wait_p50_seconds,"
                    + "matched_request_to_match_wait_p90_seconds,"
                    + "picked_up_request_to_pickup_wait_mean_seconds,"
                    + "picked_up_request_to_pickup_wait_p50_seconds,"
                    + "picked_up_request_to_pickup_wait_p90_seconds,"
                    + "delivery_vehicle_seconds,pickup_vehicle_seconds,"
                    + "cruising_vehicle_seconds,empty_vehicle_seconds,"
                    + "offline_vehicle_seconds,active_online_vehicle_seconds,"
                    + "total_vehicle_seconds,occupied_online,engaged_online");
            writer.newLine();
            writer.write(summary.toCsvRow());
            writer.newLine();
        }
    }

    public void writeHourlyCsv(Path outputPath, long startSeconds,
                               long endSeconds) throws IOException {
        Objects.requireNonNull(outputPath, "outputPath");
        createParentDirectories(outputPath);
        List<HourlyTaxiKpi> rows = hourlyMetrics(startSeconds, endSeconds);
        try (BufferedWriter writer = Files.newBufferedWriter(
                outputPath, StandardCharsets.UTF_8)) {
            writer.write("hour_start_seconds,hour_end_seconds,pending_at_start,"
                    + "arrivals,matched,timed_out,pending_at_end,accounting_difference,"
                    + "matching_share_of_available_orders,resolved_match_rate,"
                    + "matched_request_to_match_wait_mean_seconds");
            writer.newLine();
            for (HourlyTaxiKpi row : rows) {
                writer.write(row.toCsvRow());
                writer.newLine();
            }
        }
    }

    public void writeCsv(Path summaryPath, Path hourlyPath,
                         long hourlyStartSeconds, long hourlyEndSeconds) throws IOException {
        writeSummaryCsv(summaryPath);
        writeHourlyCsv(hourlyPath, hourlyStartSeconds, hourlyEndSeconds);
    }

    private List<OrderRecord> snapshotOrders() {
        orderGuard.writeLock().lock();
        try {
            return new ArrayList<>(orders.values());
        } finally {
            orderGuard.writeLock().unlock();
        }
    }

    private EnumMap<TaxiVehicleState, Long> snapshotVehicleSeconds() {
        vehicleGuard.writeLock().lock();
        try {
            EnumMap<TaxiVehicleState, Long> snapshot =
                    new EnumMap<>(TaxiVehicleState.class);
            for (TaxiVehicleState state : TaxiVehicleState.values()) {
                snapshot.put(state, vehicleSeconds.get(state).sum());
            }
            return snapshot;
        } finally {
            vehicleGuard.writeLock().unlock();
        }
    }

    private static TaxiKpiSummary buildSummary(
            Collection<OrderRecord> orderRecords,
            Map<TaxiVehicleState, Long> stateSeconds) {
        long matched = 0L;
        long pickedUp = 0L;
        long timedOut = 0L;
        long pending = 0L;
        List<Long> matchWaits = new ArrayList<>();
        List<Double> pickupWaits = new ArrayList<>();
        for (OrderRecord order : orderRecords) {
            if (order.outcome == OrderOutcome.MATCHED) {
                matched += 1L;
                matchWaits.add(order.terminalTimeSeconds - order.requestTimeSeconds);
                if (order.hasPickup()) {
                    pickedUp += 1L;
                    pickupWaits.add(order.pickupTimeSeconds - order.requestTimeSeconds);
                }
            } else if (order.outcome == OrderOutcome.TIMED_OUT) {
                timedOut += 1L;
            } else {
                pending += 1L;
            }
        }
        Collections.sort(matchWaits);
        Collections.sort(pickupWaits);
        long arrivals = orderRecords.size();
        long delivery = stateSeconds.get(TaxiVehicleState.DELIVERY);
        long pickup = stateSeconds.get(TaxiVehicleState.PICKUP);
        long cruising = stateSeconds.get(TaxiVehicleState.CRUISING);
        long empty = stateSeconds.get(TaxiVehicleState.EMPTY);
        long offline = stateSeconds.get(TaxiVehicleState.OFFLINE);
        return new TaxiKpiSummary(
                arrivals, matched, timedOut, pending,
                arrivals - matched - timedOut - pending,
                pickedUp, matched - pickedUp,
                ratio(matched, arrivals), ratio(timedOut, arrivals),
                ratio(pending, arrivals), ratio(matched, matched + timedOut),
                mean(matchWaits), percentile(matchWaits, 0.50), percentile(matchWaits, 0.90),
                meanDoubles(pickupWaits), percentileDoubles(pickupWaits, 0.50),
                percentileDoubles(pickupWaits, 0.90),
                delivery, pickup, cruising, empty, offline);
    }

    private static HourlyTaxiKpi buildHourly(Collection<OrderRecord> orders,
                                              long start, long end) {
        long arrivals = 0L;
        long matched = 0L;
        long timedOut = 0L;
        long pendingAtStart = 0L;
        long pendingAtEnd = 0L;
        List<Long> matchedWaits = new ArrayList<>();

        for (OrderRecord order : orders) {
            if (order.requestTimeSeconds >= start && order.requestTimeSeconds < end) {
                arrivals += 1L;
            }
            if (order.requestTimeSeconds < start && order.isPendingImmediatelyBefore(start)) {
                pendingAtStart += 1L;
            }
            if (order.requestTimeSeconds < end && order.isPendingImmediatelyBefore(end)) {
                pendingAtEnd += 1L;
            }
            if (order.outcome == OrderOutcome.MATCHED
                    && order.terminalTimeSeconds >= start
                    && order.terminalTimeSeconds < end) {
                matched += 1L;
                matchedWaits.add(order.terminalTimeSeconds - order.requestTimeSeconds);
            } else if (order.outcome == OrderOutcome.TIMED_OUT
                    && order.terminalTimeSeconds >= start
                    && order.terminalTimeSeconds < end) {
                timedOut += 1L;
            }
        }

        long available = pendingAtStart + arrivals;
        long accountingDifference =
                available - matched - timedOut - pendingAtEnd;
        return new HourlyTaxiKpi(
                start, end, pendingAtStart, arrivals, matched, timedOut,
                pendingAtEnd, accountingDifference,
                ratio(matched, available), ratio(matched, matched + timedOut),
                mean(matchedWaits));
    }

    private static TaxiVehicleState normalize(VehicleStatus status) {
        Objects.requireNonNull(status, "status");
        switch (status) {
            case DELIVERY:
                return TaxiVehicleState.DELIVERY;
            case PICKUP:
                return TaxiVehicleState.PICKUP;
            case CRUISING:
                return TaxiVehicleState.CRUISING;
            case EMPTY:
                return TaxiVehicleState.EMPTY;
            case OFFLINE:
            case PARKING:
            case CHARGING:
                return TaxiVehicleState.OFFLINE;
            default:
                throw new IllegalArgumentException("Unsupported vehicle status: " + status);
        }
    }

    private static double mean(Collection<Long> values) {
        if (values.isEmpty()) {
            return 0.0;
        }
        double total = 0.0;
        for (Long value : values) {
            total += value;
        }
        return total / values.size();
    }

    private static double meanDoubles(Collection<Double> values) {
        if (values.isEmpty()) {
            return 0.0;
        }
        double total = 0.0;
        for (Double value : values) {
            total += value;
        }
        return total / values.size();
    }

    /** Linear interpolation at position (n - 1) * percentile. */
    private static double percentile(List<Long> sortedValues, double percentile) {
        if (sortedValues.isEmpty()) {
            return 0.0;
        }
        double position = (sortedValues.size() - 1) * percentile;
        int lower = (int) Math.floor(position);
        int upper = (int) Math.ceil(position);
        if (lower == upper) {
            return sortedValues.get(lower);
        }
        double fraction = position - lower;
        return sortedValues.get(lower)
                + fraction * (sortedValues.get(upper) - sortedValues.get(lower));
    }

    private static double percentileDoubles(List<Double> sortedValues, double percentile) {
        if (sortedValues.isEmpty()) {
            return 0.0;
        }
        double position = (sortedValues.size() - 1) * percentile;
        int lower = (int) Math.floor(position);
        int upper = (int) Math.ceil(position);
        if (lower == upper) {
            return sortedValues.get(lower);
        }
        double fraction = position - lower;
        return sortedValues.get(lower)
                + fraction * (sortedValues.get(upper) - sortedValues.get(lower));
    }

    private static double ratio(long numerator, long denominator) {
        return denominator == 0L ? 0.0 : (double) numerator / denominator;
    }

    private static void requireNonNegativeTime(long time, String name) {
        if (time < 0L) {
            throw new IllegalArgumentException(name + " must be non-negative");
        }
    }

    private static void requireNonNegativeFiniteTime(double time, String name) {
        if (Double.isNaN(time) || Double.isInfinite(time) || time < 0.0) {
            throw new IllegalArgumentException(name + " must be finite and non-negative");
        }
    }

    private static void createParentDirectories(Path outputPath) throws IOException {
        Path absoluteParent = outputPath.toAbsolutePath().getParent();
        if (absoluteParent != null) {
            Files.createDirectories(absoluteParent);
        }
    }

    private enum OrderOutcome {
        PENDING,
        MATCHED,
        TIMED_OUT
    }

    public enum TaxiVehicleState {
        DELIVERY,
        PICKUP,
        CRUISING,
        EMPTY,
        OFFLINE
    }

    private static final class OrderRecord {
        private static final long NO_TERMINAL_TIME = -1L;
        private static final double NO_PICKUP_TIME = -1.0;

        private final long orderId;
        private final long requestTimeSeconds;
        private final OrderOutcome outcome;
        private final long terminalTimeSeconds;
        private final double pickupTimeSeconds;

        private OrderRecord(long orderId, long requestTimeSeconds,
                            OrderOutcome outcome, long terminalTimeSeconds,
                            double pickupTimeSeconds) {
            this.orderId = orderId;
            this.requestTimeSeconds = requestTimeSeconds;
            this.outcome = outcome;
            this.terminalTimeSeconds = terminalTimeSeconds;
            this.pickupTimeSeconds = pickupTimeSeconds;
        }

        private static OrderRecord arrived(long orderId, long requestTimeSeconds) {
            return new OrderRecord(
                    orderId, requestTimeSeconds, OrderOutcome.PENDING, NO_TERMINAL_TIME,
                    NO_PICKUP_TIME);
        }

        private OrderRecord withTerminal(OrderOutcome newOutcome, long eventTimeSeconds) {
            return new OrderRecord(orderId, requestTimeSeconds, newOutcome, eventTimeSeconds,
                    NO_PICKUP_TIME);
        }

        private OrderRecord withPickup(double pickupTimeSeconds) {
            return new OrderRecord(orderId, requestTimeSeconds, outcome,
                    terminalTimeSeconds, pickupTimeSeconds);
        }

        private boolean hasPickup() {
            return pickupTimeSeconds != NO_PICKUP_TIME;
        }

        private boolean isPendingImmediatelyBefore(long timeSeconds) {
            return outcome == OrderOutcome.PENDING || terminalTimeSeconds >= timeSeconds;
        }
    }

    public static final class TaxiKpiSummary {
        private final long arrivals;
        private final long matched;
        private final long timedOut;
        private final long pending;
        private final long accountingDifference;
        private final long pickedUp;
        private final long matchedNotYetPickedUp;
        private final double matchingShareOfArrivals;
        private final double timeoutShareOfArrivals;
        private final double pendingShareOfArrivals;
        private final double resolvedMatchRate;
        private final double matchedRequestToMatchWaitMeanSeconds;
        private final double matchedRequestToMatchWaitP50Seconds;
        private final double matchedRequestToMatchWaitP90Seconds;
        private final double pickedUpRequestToPickupWaitMeanSeconds;
        private final double pickedUpRequestToPickupWaitP50Seconds;
        private final double pickedUpRequestToPickupWaitP90Seconds;
        private final long deliveryVehicleSeconds;
        private final long pickupVehicleSeconds;
        private final long cruisingVehicleSeconds;
        private final long emptyVehicleSeconds;
        private final long offlineVehicleSeconds;

        private TaxiKpiSummary(
                long arrivals, long matched, long timedOut, long pending,
                long accountingDifference, long pickedUp, long matchedNotYetPickedUp,
                double matchingShareOfArrivals,
                double timeoutShareOfArrivals, double pendingShareOfArrivals,
                double resolvedMatchRate,
                double matchedRequestToMatchWaitMeanSeconds,
                double matchedRequestToMatchWaitP50Seconds,
                double matchedRequestToMatchWaitP90Seconds,
                double pickedUpRequestToPickupWaitMeanSeconds,
                double pickedUpRequestToPickupWaitP50Seconds,
                double pickedUpRequestToPickupWaitP90Seconds,
                long deliveryVehicleSeconds, long pickupVehicleSeconds,
                long cruisingVehicleSeconds, long emptyVehicleSeconds,
                long offlineVehicleSeconds) {
            this.arrivals = arrivals;
            this.matched = matched;
            this.timedOut = timedOut;
            this.pending = pending;
            this.accountingDifference = accountingDifference;
            this.pickedUp = pickedUp;
            this.matchedNotYetPickedUp = matchedNotYetPickedUp;
            this.matchingShareOfArrivals = matchingShareOfArrivals;
            this.timeoutShareOfArrivals = timeoutShareOfArrivals;
            this.pendingShareOfArrivals = pendingShareOfArrivals;
            this.resolvedMatchRate = resolvedMatchRate;
            this.matchedRequestToMatchWaitMeanSeconds =
                    matchedRequestToMatchWaitMeanSeconds;
            this.matchedRequestToMatchWaitP50Seconds =
                    matchedRequestToMatchWaitP50Seconds;
            this.matchedRequestToMatchWaitP90Seconds =
                    matchedRequestToMatchWaitP90Seconds;
            this.pickedUpRequestToPickupWaitMeanSeconds =
                    pickedUpRequestToPickupWaitMeanSeconds;
            this.pickedUpRequestToPickupWaitP50Seconds =
                    pickedUpRequestToPickupWaitP50Seconds;
            this.pickedUpRequestToPickupWaitP90Seconds =
                    pickedUpRequestToPickupWaitP90Seconds;
            this.deliveryVehicleSeconds = deliveryVehicleSeconds;
            this.pickupVehicleSeconds = pickupVehicleSeconds;
            this.cruisingVehicleSeconds = cruisingVehicleSeconds;
            this.emptyVehicleSeconds = emptyVehicleSeconds;
            this.offlineVehicleSeconds = offlineVehicleSeconds;
        }

        public long getArrivals() {
            return arrivals;
        }

        public long getMatched() {
            return matched;
        }

        public long getTimedOut() {
            return timedOut;
        }

        public long getPending() {
            return pending;
        }

        public long getAccountingDifference() {
            return accountingDifference;
        }

        public long getPickedUp() {
            return pickedUp;
        }

        public long getMatchedNotYetPickedUp() {
            return matchedNotYetPickedUp;
        }

        public double getMatchingShareOfArrivals() {
            return matchingShareOfArrivals;
        }

        public double getMatchingRate() {
            return matchingShareOfArrivals;
        }

        public double getTimeoutShareOfArrivals() {
            return timeoutShareOfArrivals;
        }

        public double getPendingShareOfArrivals() {
            return pendingShareOfArrivals;
        }

        public double getResolvedMatchRate() {
            return resolvedMatchRate;
        }

        public double getMatchedRequestToMatchWaitMeanSeconds() {
            return matchedRequestToMatchWaitMeanSeconds;
        }

        public double getMatchedRequestToMatchWaitP50Seconds() {
            return matchedRequestToMatchWaitP50Seconds;
        }

        public double getMatchedRequestToMatchWaitP90Seconds() {
            return matchedRequestToMatchWaitP90Seconds;
        }

        public double getPickedUpRequestToPickupWaitMeanSeconds() {
            return pickedUpRequestToPickupWaitMeanSeconds;
        }

        public double getPickedUpRequestToPickupWaitP50Seconds() {
            return pickedUpRequestToPickupWaitP50Seconds;
        }

        public double getPickedUpRequestToPickupWaitP90Seconds() {
            return pickedUpRequestToPickupWaitP90Seconds;
        }

        public long getDeliveryVehicleSeconds() {
            return deliveryVehicleSeconds;
        }

        public long getPickupVehicleSeconds() {
            return pickupVehicleSeconds;
        }

        public long getCruisingVehicleSeconds() {
            return cruisingVehicleSeconds;
        }

        public long getEmptyVehicleSeconds() {
            return emptyVehicleSeconds;
        }

        public long getOfflineVehicleSeconds() {
            return offlineVehicleSeconds;
        }

        public long getActiveOnlineVehicleSeconds() {
            return deliveryVehicleSeconds + pickupVehicleSeconds
                    + cruisingVehicleSeconds + emptyVehicleSeconds;
        }

        public long getTotalVehicleSeconds() {
            return getActiveOnlineVehicleSeconds() + offlineVehicleSeconds;
        }

        public double getOccupiedOnline() {
            return ratio(deliveryVehicleSeconds, getActiveOnlineVehicleSeconds());
        }

        public double getEngagedOnline() {
            return ratio(deliveryVehicleSeconds + pickupVehicleSeconds,
                    getActiveOnlineVehicleSeconds());
        }

        private String toCsvRow() {
            return arrivals + "," + matched + "," + timedOut + "," + pending + ","
                    + accountingDifference + "," + pickedUp + ","
                    + matchedNotYetPickedUp + "," + matchingShareOfArrivals + ","
                    + timeoutShareOfArrivals + "," + pendingShareOfArrivals + ","
                    + resolvedMatchRate + "," + matchedRequestToMatchWaitMeanSeconds + ","
                    + matchedRequestToMatchWaitP50Seconds + ","
                    + matchedRequestToMatchWaitP90Seconds + ","
                    + pickedUpRequestToPickupWaitMeanSeconds + ","
                    + pickedUpRequestToPickupWaitP50Seconds + ","
                    + pickedUpRequestToPickupWaitP90Seconds + ","
                    + deliveryVehicleSeconds + "," + pickupVehicleSeconds + ","
                    + cruisingVehicleSeconds + "," + emptyVehicleSeconds + ","
                    + offlineVehicleSeconds + "," + getActiveOnlineVehicleSeconds() + ","
                    + getTotalVehicleSeconds() + "," + getOccupiedOnline() + ","
                    + getEngagedOnline();
        }
    }

    public static final class HourlyTaxiKpi {
        private final long hourStartSeconds;
        private final long hourEndSeconds;
        private final long pendingAtStart;
        private final long arrivals;
        private final long matched;
        private final long timedOut;
        private final long pendingAtEnd;
        private final long accountingDifference;
        private final double matchingShareOfAvailableOrders;
        private final double resolvedMatchRate;
        private final double matchedRequestToMatchWaitMeanSeconds;

        private HourlyTaxiKpi(
                long hourStartSeconds, long hourEndSeconds, long pendingAtStart,
                long arrivals, long matched, long timedOut, long pendingAtEnd,
                long accountingDifference, double matchingShareOfAvailableOrders,
                double resolvedMatchRate,
                double matchedRequestToMatchWaitMeanSeconds) {
            this.hourStartSeconds = hourStartSeconds;
            this.hourEndSeconds = hourEndSeconds;
            this.pendingAtStart = pendingAtStart;
            this.arrivals = arrivals;
            this.matched = matched;
            this.timedOut = timedOut;
            this.pendingAtEnd = pendingAtEnd;
            this.accountingDifference = accountingDifference;
            this.matchingShareOfAvailableOrders = matchingShareOfAvailableOrders;
            this.resolvedMatchRate = resolvedMatchRate;
            this.matchedRequestToMatchWaitMeanSeconds =
                    matchedRequestToMatchWaitMeanSeconds;
        }

        public long getHourStartSeconds() {
            return hourStartSeconds;
        }

        public long getHourEndSeconds() {
            return hourEndSeconds;
        }

        public long getPendingAtStart() {
            return pendingAtStart;
        }

        public long getArrivals() {
            return arrivals;
        }

        public long getMatched() {
            return matched;
        }

        public long getTimedOut() {
            return timedOut;
        }

        public long getPendingAtEnd() {
            return pendingAtEnd;
        }

        public long getAccountingDifference() {
            return accountingDifference;
        }

        public double getMatchingShareOfAvailableOrders() {
            return matchingShareOfAvailableOrders;
        }

        public double getResolvedMatchRate() {
            return resolvedMatchRate;
        }

        public double getMatchedRequestToMatchWaitMeanSeconds() {
            return matchedRequestToMatchWaitMeanSeconds;
        }

        private String toCsvRow() {
            return hourStartSeconds + "," + hourEndSeconds + "," + pendingAtStart + ","
                    + arrivals + "," + matched + "," + timedOut + "," + pendingAtEnd
                    + "," + accountingDifference + "," + matchingShareOfAvailableOrders
                    + "," + resolvedMatchRate + ","
                    + matchedRequestToMatchWaitMeanSeconds;
        }
    }
}
