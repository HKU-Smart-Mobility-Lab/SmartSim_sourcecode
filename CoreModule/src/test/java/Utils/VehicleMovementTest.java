package Utils;

import org.junit.jupiter.api.Test;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VehicleMovementTest {

    @Test
    void crossesEveryCompletedLinkWithinOneStep() {
        List<Link> path = path(10.0, 10.0, 10.0);
        VehicleMovement.State initial = VehicleMovement.initialState(path, 10.0);

        VehicleMovement.StepResult result = VehicleMovement.advance(
                path, initial, 10.0, 100.0, 2.5);

        assertEquals(2, result.getCrossings().size());
        assertEquals(path.get(0), result.getCrossings().get(0).getLink());
        assertEquals(101.0, result.getCrossings().get(0).getEventTimeSeconds(), 1e-9);
        assertEquals(path.get(1), result.getCrossings().get(1).getLink());
        assertEquals(102.0, result.getCrossings().get(1).getEventTimeSeconds(), 1e-9);
        assertEquals(3, result.getNextNodeIndex());
        assertEquals(0.5, result.getRemainingTimeToNextNodeSeconds(), 1e-9);
        assertFalse(result.isComplete());
    }

    @Test
    void crossingExactlyAtStepBoundaryIsIncluded() {
        List<Link> path = path(50.0);

        VehicleMovement.StepResult result = VehicleMovement.advance(
                path, 1, 5.0, 10.0, 3595.0, 5.0);

        assertEquals(1, result.getCrossings().size());
        assertEquals(3600.0, result.getCrossings().get(0).getEventTimeSeconds(), 1e-9);
        assertEquals(2, result.getNextNodeIndex());
        assertEquals(0.0, result.getRemainingTimeToNextNodeSeconds(), 1e-9);
        assertTrue(result.isComplete());
    }

    @Test
    void carriesRemainingTimeWhenNoNodeIsReached() {
        List<Link> path = path(100.0, 100.0);

        VehicleMovement.StepResult result = VehicleMovement.advance(
                path, 1, 8.0, 10.0, 0.0, 5.0);

        assertTrue(result.getCrossings().isEmpty());
        assertEquals(1, result.getNextNodeIndex());
        assertEquals(3.0, result.getRemainingTimeToNextNodeSeconds(), 1e-9);
        assertFalse(result.isComplete());
    }

    @Test
    void completesSingleLinkPathExactlyOnce() {
        List<Link> path = path(10.0);
        VehicleMovement.State initial = VehicleMovement.initialState(path, 10.0);

        VehicleMovement.StepResult completed = VehicleMovement.advance(
                path, initial, 10.0, 20.0, 5.0);
        VehicleMovement.StepResult nextStep = VehicleMovement.advance(
                path, completed.getState(), 10.0, 25.0, 5.0);

        assertEquals(1, completed.getCrossings().size());
        assertTrue(completed.isComplete());
        assertTrue(nextStep.getCrossings().isEmpty());
        assertTrue(nextStep.isComplete());
    }

    @Test
    void zeroLengthLinksCannotCauseAnInfiniteLoop() {
        List<Link> path = path(0.0, 0.0, 10.0);
        VehicleMovement.State initial = VehicleMovement.initialState(path, 10.0);

        VehicleMovement.StepResult result = VehicleMovement.advance(
                path, initial, 10.0, 40.0, 0.0);

        assertEquals(2, result.getCrossings().size());
        assertEquals(3, result.getNextNodeIndex());
        assertEquals(1.0, result.getRemainingTimeToNextNodeSeconds(), 1e-9);
    }

    @Test
    void rejectsInvalidMovementState() {
        List<Link> path = path(10.0);

        assertThrows(IllegalArgumentException.class,
                () -> VehicleMovement.advance(path, 0, 1.0, 10.0, 0.0, 5.0));
        assertThrows(IllegalArgumentException.class,
                () -> VehicleMovement.advance(path, 1, 1.0, 0.0, 0.0, 5.0));
        assertThrows(IllegalArgumentException.class,
                () -> VehicleMovement.advance(path, 2, 1.0, 10.0, 0.0, 5.0));
    }

    @Test
    void emptyPathStartsAndRemainsComplete() {
        List<Link> path = Collections.emptyList();
        VehicleMovement.State initial = VehicleMovement.initialState(path, 10.0);

        VehicleMovement.StepResult result = VehicleMovement.advance(
                path, initial, 10.0, 0.0, 5.0);

        assertTrue(result.isComplete());
        assertEquals(1, result.getNextNodeIndex());
        assertTrue(result.getCrossings().isEmpty());
    }

    private static List<Link> path(double... lengths) {
        Network network = NetworkUtils.createNetwork();
        List<Node> nodes = new ArrayList<>();
        for (int i = 0; i <= lengths.length; i++) {
            Node node = network.getFactory().createNode(
                    Id.createNodeId("n" + i), new Coord(i * 10.0, 0.0));
            network.addNode(node);
            nodes.add(node);
        }

        Link[] links = new Link[lengths.length];
        for (int i = 0; i < lengths.length; i++) {
            Link link = network.getFactory().createLink(
                    Id.createLinkId("l" + i), nodes.get(i), nodes.get(i + 1));
            link.setLength(lengths[i]);
            network.addLink(link);
            links[i] = link;
        }
        return Arrays.asList(links);
    }
}
