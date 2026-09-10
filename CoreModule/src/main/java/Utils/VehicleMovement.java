package Utils;

import org.matsim.api.core.v01.network.Link;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Stateless path movement helper that preserves every link crossing within a simulation step.
 *
 * <p>{@code nextNodeIndex} is one-based and denotes the next path node to be reached. Therefore,
 * the pending link is {@code pathLinks.get(nextNodeIndex - 1)}. A value of
 * {@code pathLinks.size() + 1} means that the path is complete.</p>
 */
public final class VehicleMovement {

    private VehicleMovement() {
    }

    /**
     * Creates the initial movement state for a path.
     *
     * @param pathLinks ordered, directed links of the path
     * @param speedMetersPerSecond speed used to traverse the first link
     * @return initial state; an empty path is already complete
     */
    public static State initialState(List<Link> pathLinks, double speedMetersPerSecond) {
        validatePath(pathLinks);
        validatePositiveFinite(speedMetersPerSecond, "speedMetersPerSecond");
        if (pathLinks.isEmpty()) {
            return new State(1, 0.0);
        }
        return new State(1, travelTime(pathLinks.get(0), speedMetersPerSecond));
    }

    /**
     * Advances a path state by one simulation step.
     *
     * @param pathLinks ordered, directed links of the path
     * @param state state at the beginning of the step
     * @param speedMetersPerSecond speed used for links entered during this step
     * @param stepStartTimeSeconds absolute simulation time at the beginning of the step
     * @param deltaSeconds length of the simulation step
     * @return the new state and every completed-link crossing, in chronological order
     */
    public static StepResult advance(List<Link> pathLinks,
                                     State state,
                                     double speedMetersPerSecond,
                                     double stepStartTimeSeconds,
                                     double deltaSeconds) {
        if (state == null) {
            throw new IllegalArgumentException("state must not be null");
        }
        return advance(pathLinks, state.getNextNodeIndex(), state.getRemainingTimeToNextNodeSeconds(),
                speedMetersPerSecond, stepStartTimeSeconds, deltaSeconds);
    }

    /**
     * Advances a path by one simulation step using explicit state values.
     */
    public static StepResult advance(List<Link> pathLinks,
                                     int nextNodeIndex,
                                     double remainingTimeToNextNodeSeconds,
                                     double speedMetersPerSecond,
                                     double stepStartTimeSeconds,
                                     double deltaSeconds) {
        validatePath(pathLinks);
        validatePositiveFinite(speedMetersPerSecond, "speedMetersPerSecond");
        validateFinite(stepStartTimeSeconds, "stepStartTimeSeconds");
        validateNonNegativeFinite(deltaSeconds, "deltaSeconds");
        validateNonNegativeFinite(remainingTimeToNextNodeSeconds,
                "remainingTimeToNextNodeSeconds");

        int completedIndex = pathLinks.size() + 1;
        if (nextNodeIndex < 1 || nextNodeIndex > completedIndex) {
            throw new IllegalArgumentException("nextNodeIndex must be in [1, pathLinks.size() + 1]");
        }
        if (nextNodeIndex == completedIndex) {
            if (remainingTimeToNextNodeSeconds != 0.0) {
                throw new IllegalArgumentException("a completed path must have zero remaining time");
            }
            return new StepResult(new State(nextNodeIndex, 0.0), Collections.emptyList(), true);
        }

        int updatedNextNodeIndex = nextNodeIndex;
        double remaining = remainingTimeToNextNodeSeconds;
        double timeLeftInStep = deltaSeconds;
        double elapsedInStep = 0.0;
        List<Crossing> crossings = new ArrayList<>();

        while (updatedNextNodeIndex <= pathLinks.size()) {
            if (remaining > timeLeftInStep) {
                remaining -= timeLeftInStep;
                timeLeftInStep = 0.0;
                break;
            }

            elapsedInStep += remaining;
            timeLeftInStep = Math.max(0.0, timeLeftInStep - remaining);

            Link completedLink = pathLinks.get(updatedNextNodeIndex - 1);
            crossings.add(new Crossing(stepStartTimeSeconds + elapsedInStep, completedLink));
            updatedNextNodeIndex += 1;

            if (updatedNextNodeIndex > pathLinks.size()) {
                remaining = 0.0;
                break;
            }

            remaining = travelTime(pathLinks.get(updatedNextNodeIndex - 1), speedMetersPerSecond);
        }

        boolean complete = updatedNextNodeIndex == completedIndex;
        State updatedState = new State(updatedNextNodeIndex, complete ? 0.0 : remaining);
        return new StepResult(updatedState, crossings, complete);
    }

    private static double travelTime(Link link, double speedMetersPerSecond) {
        double length = link.getLength();
        validateNonNegativeFinite(length, "link length");
        return length / speedMetersPerSecond;
    }

    private static void validatePath(List<Link> pathLinks) {
        if (pathLinks == null) {
            throw new IllegalArgumentException("pathLinks must not be null");
        }
        for (Link link : pathLinks) {
            if (link == null) {
                throw new IllegalArgumentException("pathLinks must not contain null links");
            }
        }
    }

    private static void validatePositiveFinite(double value, String name) {
        validateFinite(value, name);
        if (value <= 0.0) {
            throw new IllegalArgumentException(name + " must be greater than zero");
        }
    }

    private static void validateNonNegativeFinite(double value, String name) {
        validateFinite(value, name);
        if (value < 0.0) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
    }

    private static void validateFinite(double value, String name) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }

    /** State required to continue a path in the next simulation step. */
    public static final class State {
        private final int nextNodeIndex;
        private final double remainingTimeToNextNodeSeconds;

        public State(int nextNodeIndex, double remainingTimeToNextNodeSeconds) {
            this.nextNodeIndex = nextNodeIndex;
            this.remainingTimeToNextNodeSeconds = remainingTimeToNextNodeSeconds;
        }

        public int getNextNodeIndex() {
            return nextNodeIndex;
        }

        public double getRemainingTimeToNextNodeSeconds() {
            return remainingTimeToNextNodeSeconds;
        }
    }

    /** A completed directed-link traversal. */
    public static final class Crossing {
        private final double eventTimeSeconds;
        private final Link link;

        private Crossing(double eventTimeSeconds, Link link) {
            this.eventTimeSeconds = eventTimeSeconds;
            this.link = link;
        }

        public double getEventTimeSeconds() {
            return eventTimeSeconds;
        }

        public Link getLink() {
            return link;
        }
    }

    /** Result of one movement step. */
    public static final class StepResult {
        private final State state;
        private final List<Crossing> crossings;
        private final boolean complete;

        private StepResult(State state, List<Crossing> crossings, boolean complete) {
            this.state = state;
            this.crossings = Collections.unmodifiableList(new ArrayList<>(crossings));
            this.complete = complete;
        }

        public State getState() {
            return state;
        }

        public int getNextNodeIndex() {
            return state.getNextNodeIndex();
        }

        public double getRemainingTimeToNextNodeSeconds() {
            return state.getRemainingTimeToNextNodeSeconds();
        }

        public List<Crossing> getCrossings() {
            return crossings;
        }

        public boolean isComplete() {
            return complete;
        }
    }
}
