package Utils;

import EntityModule.Transportation.VehicleStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaxiKpiRecorderTest {

    private static final double EPSILON = 1.0e-9;

    @Test
    void recordsOutcomesWaitDistributionAndAccountingIdentity() {
        TaxiKpiRecorder recorder = new TaxiKpiRecorder();

        recorder.recordArrival(1L, 0L);
        recorder.recordArrival(2L, 5L);
        recorder.recordArrival(3L, 0L);
        recorder.recordArrival(4L, 0L);
        assertTrue(recorder.recordMatched(1L, 10L));
        assertTrue(recorder.recordMatched(2L, 35L));
        assertTrue(recorder.recordPickedUp(1L, 12.5));
        assertTrue(recorder.recordTimedOut(3L, 60L));

        TaxiKpiRecorder.TaxiKpiSummary summary = recorder.snapshot();
        assertEquals(4L, summary.getArrivals());
        assertEquals(2L, summary.getMatched());
        assertEquals(1L, summary.getTimedOut());
        assertEquals(1L, summary.getPending());
        assertEquals(0L, summary.getAccountingDifference());
        assertEquals(1L, summary.getPickedUp());
        assertEquals(1L, summary.getMatchedNotYetPickedUp());
        assertEquals(0.5, summary.getMatchingShareOfArrivals(), EPSILON);
        assertEquals(0.25, summary.getTimeoutShareOfArrivals(), EPSILON);
        assertEquals(0.25, summary.getPendingShareOfArrivals(), EPSILON);
        assertEquals(2.0 / 3.0, summary.getResolvedMatchRate(), EPSILON);
        assertEquals(20.0, summary.getMatchedRequestToMatchWaitMeanSeconds(), EPSILON);
        assertEquals(20.0, summary.getMatchedRequestToMatchWaitP50Seconds(), EPSILON);
        assertEquals(28.0, summary.getMatchedRequestToMatchWaitP90Seconds(), EPSILON);
        assertEquals(12.5, summary.getPickedUpRequestToPickupWaitMeanSeconds(), EPSILON);
        assertEquals(12.5, summary.getPickedUpRequestToPickupWaitP50Seconds(), EPSILON);
        assertEquals(12.5, summary.getPickedUpRequestToPickupWaitP90Seconds(), EPSILON);

        assertFalse(recorder.recordMatched(1L, 10L));
        assertThrows(IllegalStateException.class,
                () -> recorder.recordTimedOut(1L, 20L));
        assertThrows(IllegalStateException.class,
                () -> recorder.recordMatched(99L, 20L));
    }

    @Test
    void pickupRequiresMatchAndRejectsConflictingTimes() {
        TaxiKpiRecorder recorder = new TaxiKpiRecorder();
        recorder.recordArrival(1L, 10L);

        assertThrows(IllegalStateException.class,
                () -> recorder.recordPickedUp(1L, 12.0));
        recorder.recordMatched(1L, 15L);
        assertThrows(IllegalArgumentException.class,
                () -> recorder.recordPickedUp(1L, 14.999));
        assertTrue(recorder.recordPickedUp(1L, 18.25));
        assertFalse(recorder.recordPickedUp(1L, 18.25));
        assertThrows(IllegalStateException.class,
                () -> recorder.recordPickedUp(1L, 19.0));
        assertThrows(IllegalArgumentException.class,
                () -> recorder.recordPickedUp(1L, Double.NaN));

        recorder.recordArrival(2L, 0L);
        recorder.recordTimedOut(2L, 20L);
        assertThrows(IllegalStateException.class,
                () -> recorder.recordPickedUp(2L, 20.0));
        assertThrows(IllegalStateException.class,
                () -> recorder.recordPickedUp(99L, 20.0));
    }

    @Test
    void calculatesSubStepRequestToPickupDistribution() {
        TaxiKpiRecorder recorder = new TaxiKpiRecorder();
        double[] pickupTimes = {10.25, 20.5, 30.75};
        for (int i = 0; i < pickupTimes.length; i++) {
            recorder.recordArrival(i, 0L);
            recorder.recordMatched(i, 5L);
            recorder.recordPickedUp(i, pickupTimes[i]);
        }

        TaxiKpiRecorder.TaxiKpiSummary summary = recorder.snapshot();
        assertEquals(3L, summary.getPickedUp());
        assertEquals(0L, summary.getMatchedNotYetPickedUp());
        assertEquals(20.5, summary.getPickedUpRequestToPickupWaitMeanSeconds(), EPSILON);
        assertEquals(20.5, summary.getPickedUpRequestToPickupWaitP50Seconds(), EPSILON);
        assertEquals(28.7, summary.getPickedUpRequestToPickupWaitP90Seconds(), EPSILON);
    }

    @Test
    void accumulatesNormalizedVehicleSecondsAndOnlineUtilization() {
        TaxiKpiRecorder recorder = new TaxiKpiRecorder();

        recorder.recordVehicleState(VehicleStatus.DELIVERY, 10L);
        recorder.recordVehicleState(VehicleStatus.PICKUP, 5L);
        recorder.recordVehicleState(VehicleStatus.CRUISING, 15L);
        recorder.recordVehicleState(VehicleStatus.EMPTY, 20L);
        recorder.recordVehicleState(VehicleStatus.OFFLINE, 3L);
        recorder.recordVehicleState(VehicleStatus.PARKING, 4L);
        recorder.recordVehicleState(VehicleStatus.CHARGING, 3L);

        TaxiKpiRecorder.TaxiKpiSummary summary = recorder.snapshot();
        assertEquals(10L, summary.getDeliveryVehicleSeconds());
        assertEquals(5L, summary.getPickupVehicleSeconds());
        assertEquals(15L, summary.getCruisingVehicleSeconds());
        assertEquals(20L, summary.getEmptyVehicleSeconds());
        assertEquals(10L, summary.getOfflineVehicleSeconds());
        assertEquals(50L, summary.getActiveOnlineVehicleSeconds());
        assertEquals(60L, summary.getTotalVehicleSeconds());
        assertEquals(0.2, summary.getOccupiedOnline(), EPSILON);
        assertEquals(0.3, summary.getEngagedOnline(), EPSILON);
    }

    @Test
    void hourlyRowsCarryBacklogAcrossHourBoundary() {
        TaxiKpiRecorder recorder = new TaxiKpiRecorder();
        recorder.recordArrival(1L, 100L);
        recorder.recordMatched(1L, 200L);
        recorder.recordArrival(2L, 3500L);
        recorder.recordMatched(2L, 3700L);
        recorder.recordArrival(3L, 4000L);
        recorder.recordTimedOut(3L, 5000L);
        recorder.recordArrival(4L, 7000L);

        List<TaxiKpiRecorder.HourlyTaxiKpi> rows =
                recorder.hourlyMetrics(0L, 7200L);
        assertEquals(2, rows.size());

        TaxiKpiRecorder.HourlyTaxiKpi first = rows.get(0);
        assertEquals(0L, first.getPendingAtStart());
        assertEquals(2L, first.getArrivals());
        assertEquals(1L, first.getMatched());
        assertEquals(0L, first.getTimedOut());
        assertEquals(1L, first.getPendingAtEnd());
        assertEquals(0L, first.getAccountingDifference());

        TaxiKpiRecorder.HourlyTaxiKpi second = rows.get(1);
        assertEquals(1L, second.getPendingAtStart());
        assertEquals(2L, second.getArrivals());
        assertEquals(1L, second.getMatched());
        assertEquals(1L, second.getTimedOut());
        assertEquals(1L, second.getPendingAtEnd());
        assertEquals(0L, second.getAccountingDifference());
        assertEquals(1.0 / 3.0,
                second.getMatchingShareOfAvailableOrders(), EPSILON);
        assertEquals(0.5, second.getResolvedMatchRate(), EPSILON);
        assertEquals(200.0,
                second.getMatchedRequestToMatchWaitMeanSeconds(), EPSILON);
    }

    @Test
    void writesMachineReadableSummaryAndHourlyCsv(@TempDir Path tempDir)
            throws Exception {
        TaxiKpiRecorder recorder = new TaxiKpiRecorder();
        recorder.recordArrival(1L, 0L);
        recorder.recordMatched(1L, 12L);
        recorder.recordVehicleState(VehicleStatus.DELIVERY, 5L);

        Path summaryPath = tempDir.resolve("nested/taxi_summary.csv");
        Path hourlyPath = tempDir.resolve("nested/taxi_hourly.csv");
        recorder.writeCsv(summaryPath, hourlyPath, 0L, 3600L);

        List<String> summaryLines = Files.readAllLines(summaryPath);
        List<String> hourlyLines = Files.readAllLines(hourlyPath);
        assertEquals(2, summaryLines.size());
        assertTrue(summaryLines.get(0).startsWith(
                "arrivals,matched,timed_out,pending,accounting_difference"));
        assertTrue(summaryLines.get(0).contains(
                "picked_up,matched_not_yet_picked_up"));
        assertTrue(summaryLines.get(0).contains(
                "picked_up_request_to_pickup_wait_mean_seconds"));
        assertTrue(summaryLines.get(1).startsWith("1,1,0,0,0,"));
        assertEquals(2, hourlyLines.size());
        assertTrue(hourlyLines.get(0).startsWith(
                "hour_start_seconds,hour_end_seconds,pending_at_start"));
        assertTrue(hourlyLines.get(1).startsWith("0,3600,0,1,1,0,0,0,"));
    }

    @Test
    void supportsConcurrentOrderAndVehicleUpdates() throws Exception {
        TaxiKpiRecorder recorder = new TaxiKpiRecorder();
        int orderCount = 1000;
        for (int i = 0; i < orderCount; i++) {
            recorder.recordArrival(i, 0L);
        }

        ExecutorService executor = Executors.newFixedThreadPool(8);
        List<Future<?>> futures = new ArrayList<>();
        VehicleStatus[] states = {
                VehicleStatus.DELIVERY,
                VehicleStatus.PICKUP,
                VehicleStatus.CRUISING,
                VehicleStatus.EMPTY,
                VehicleStatus.OFFLINE
        };
        for (int i = 0; i < orderCount; i++) {
            final int orderId = i;
            futures.add(executor.submit(() -> {
                if (orderId < 400) {
                    recorder.recordMatched(orderId, 10L);
                } else if (orderId < 700) {
                    recorder.recordTimedOut(orderId, 20L);
                }
                recorder.recordVehicleState(states[orderId % states.length], 1L);
            }));
        }
        for (Future<?> future : futures) {
            future.get();
        }
        executor.shutdown();
        assertTrue(executor.awaitTermination(10L, TimeUnit.SECONDS));

        TaxiKpiRecorder.TaxiKpiSummary summary = recorder.snapshot();
        assertEquals(1000L, summary.getArrivals());
        assertEquals(400L, summary.getMatched());
        assertEquals(300L, summary.getTimedOut());
        assertEquals(300L, summary.getPending());
        assertEquals(0L, summary.getAccountingDifference());
        assertEquals(1000L, summary.getTotalVehicleSeconds());
        assertEquals(200L, summary.getOfflineVehicleSeconds());
        assertEquals(0.25, summary.getOccupiedOnline(), EPSILON);
        assertEquals(0.5, summary.getEngagedOnline(), EPSILON);
    }
}
