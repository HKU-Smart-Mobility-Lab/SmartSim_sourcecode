package Utils;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LinkFlowRecorderTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void aggregatesByHourDirectedLinkAndVehicleClass() {
        LinkFlowRecorder recorder = new LinkFlowRecorder();
        Link forward = link("road_f", "a", "b", 114.0, 22.0, 114.1, 22.1, 12345L);
        Link reverse = link("road_r", "b", "a", 114.1, 22.1, 114.0, 22.0, 12345L);

        recorder.recordCrossing(3599.9, forward, "taxi");
        recorder.recordCrossing(3599.9, forward, "taxi");
        recorder.recordCrossing(3600.0, forward, "taxi");
        recorder.recordCrossing(3599.9, forward, "private_car");
        recorder.recordCrossing(3599.9, reverse, "taxi");

        List<LinkFlowRecorder.FlowRecord> rows = recorder.snapshot();
        assertEquals(4, rows.size());
        assertEquals(5L, recorder.getTotalCount());

        LinkFlowRecorder.FlowRecord firstHourForwardTaxi = rows.stream()
                .filter(row -> row.getHourStartSecond() == 0L)
                .filter(row -> row.getLinkId().equals("road_f"))
                .filter(row -> row.getVehicleClass().equals("taxi"))
                .findFirst()
                .orElseThrow(AssertionError::new);
        assertEquals(2L, firstHourForwardTaxi.getCount());
        assertEquals("a->b", firstHourForwardTaxi.getDirection());
        assertEquals("12345", firstHourForwardTaxi.getOriginalWayId());
        assertFalse(firstHourForwardTaxi.isUnresolved());
    }

    @Test
    void keepsUnresolvedCrossingsAsDiagnosticRows() {
        LinkFlowRecorder recorder = new LinkFlowRecorder();

        recorder.recordUnresolved(7201.0, "missing_from", "missing_to", "bus");
        recorder.recordUnresolved(7202.0, "missing_from", "missing_to", "bus");

        LinkFlowRecorder.FlowRecord row = recorder.snapshot().get(0);
        assertEquals(7200L, row.getHourStartSecond());
        assertEquals(2, row.getHourOfDay());
        assertEquals("", row.getLinkId());
        assertEquals("missing_from->missing_to", row.getDirection());
        assertEquals(2L, row.getCount());
        assertTrue(row.isUnresolved());
    }

    @Test
    void concurrentWritersDoNotLoseCrossings() throws Exception {
        LinkFlowRecorder recorder = new LinkFlowRecorder();
        Link link = link("shared", "a", "b", 0.0, 0.0, 1.0, 1.0, 99L);
        int workers = 8;
        int eventsPerWorker = 2_000;
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(workers);

        for (int worker = 0; worker < workers; worker++) {
            executor.execute(() -> {
                ready.countDown();
                try {
                    start.await();
                    for (int i = 0; i < eventsPerWorker; i++) {
                        recorder.recordCrossing(100.0, link, "taxi");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        executor.shutdownNow();

        assertEquals((long) workers * eventsPerWorker, recorder.getTotalCount());
        assertEquals(1, recorder.size());
        assertEquals((long) workers * eventsPerWorker, recorder.snapshot().get(0).getCount());
    }

    @Test
    void preservesMetadataAndAggregationAcrossCommonAndFallbackHours() {
        LinkFlowRecorder recorder = new LinkFlowRecorder();
        Link link = link("stable", "a", "b", 0.0, 0.0, 1.0, 1.0, 100L);

        recorder.recordCrossing(10.0, link, "taxi");
        recorder.recordCrossing(3610.0, link, "private_car");
        recorder.recordCrossing(8 * 24 * 3600.0, link, " taxi ");

        List<LinkFlowRecorder.FlowRecord> rows = recorder.snapshot();
        assertEquals(3, rows.size());
        assertEquals(3L, recorder.getTotalCount());
        assertTrue(rows.stream().allMatch(row -> row.getOriginalWayId().equals("100")));
        assertTrue(rows.stream().anyMatch(row -> row.getHourStartSecond() == 8L * 24L * 3600L
                && row.getVehicleClass().equals("taxi")));
    }

    @Test
    void writesDeterministicLongFormatCsvAndCanBeCleared() throws Exception {
        LinkFlowRecorder recorder = new LinkFlowRecorder();
        Link link = link("road,quoted", "from", "to", 10.0, 20.0, 30.0, 40.0, 5678L);
        recorder.recordCrossing(3601.0, link, "taxi");
        recorder.recordUnresolved(3602.0, "x", "y", "private_car");

        Path csv = temporaryDirectory.resolve("nested").resolve("link_flow.csv");
        recorder.writeCsv(csv);

        List<String> lines = Files.readAllLines(csv, StandardCharsets.UTF_8);
        assertEquals(3, lines.size());
        assertEquals("hour_start_second,hour_of_day,link_id,from_node_id,to_node_id,origid,"
                + "link_x,link_y,from_x,from_y,to_x,to_y,direction,vehicle_class,count,unresolved",
                lines.get(0));
        assertTrue(lines.stream().anyMatch(line -> line.contains("\"road,quoted\"")));
        assertTrue(lines.stream().anyMatch(line -> line.endsWith(",true")));

        recorder.clear();
        assertEquals(0, recorder.size());
        assertEquals(0L, recorder.getTotalCount());
    }

    private static Link link(String linkId,
                             String fromId,
                             String toId,
                             double fromX,
                             double fromY,
                             double toX,
                             double toY,
                             Object originalWayId) {
        Network network = NetworkUtils.createNetwork();
        Node from = network.getFactory().createNode(Id.createNodeId(fromId), new Coord(fromX, fromY));
        Node to = network.getFactory().createNode(Id.createNodeId(toId), new Coord(toX, toY));
        network.addNode(from);
        network.addNode(to);
        Link link = network.getFactory().createLink(Id.createLinkId(linkId), from, to);
        link.setLength(100.0);
        link.getAttributes().putAttribute("origid", originalWayId);
        network.addLink(link);
        return link;
    }
}
