package OSMModule;

import static java.time.LocalTime.now;
import Utils.SimUtil;
import com.slimjars.dist.gnu.trove.list.TLongList;
import com.slimjars.dist.gnu.trove.list.array.TLongArrayList;
import de.topobyte.osm4j.core.model.iface.OsmNode;
import de.topobyte.osm4j.core.model.iface.OsmWay;
import de.topobyte.osm4j.core.model.util.OsmModelUtil;
import lombok.Getter;
import lombok.Setter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Network;
import org.matsim.api.core.v01.network.NetworkFactory;
import org.matsim.api.core.v01.network.Node;
import org.matsim.contrib.osm.networkReader.PbfParser;
import org.matsim.contrib.osm.networkReader.SupersonicOsmNetworkReader;
import org.matsim.core.network.NetworkUtils;
import org.matsim.core.router.AStarEuclideanFactory;
import org.matsim.core.router.DijkstraFactory;
import org.matsim.core.router.costcalculators.OnlyTimeDependentTravelDisutility;
import org.matsim.core.router.util.LeastCostPathCalculator;
import org.matsim.core.router.util.TravelDisutility;
import org.matsim.core.router.util.TravelTime;
import org.matsim.core.trafficmonitoring.FreeSpeedTravelTime;
import org.matsim.core.utils.geometry.CoordUtils;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.NumberFormat;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/11/25 20:24
 */
@Getter
@Setter
public class NetworkV2 {

    private static final Logger log = LogManager.getLogger(NetworkV2.class);

    private static final NumberFormat numberFormat = NumberFormat.getNumberInstance(Locale.UK);
    private final Map<String, LinkProperties> linkProperties = LinkProperties.createLinkProperties();

    private final Predicate<Long> preserveNodeWithId = (id) -> {
        return false;
    };

    AfterLinkCreated afterLinkCreated = (link, tags, isReverse) -> {
    };

    BiPredicate<Coord, Integer> includeLinkAtCoordWithHierarchy = (coord, level) -> {
        return true;
    };

    private static final Set<String> reverseTags = new HashSet(Arrays.asList("-1", "reverse"));
    private static final Set<String> oneWayTags = new HashSet(Arrays.asList("yes", "true", "1"));
    private static final Set<String> notOneWayTags = new HashSet(Arrays.asList("no", "false", "0"));
    private final BiPredicate<Coord, Integer> linkFilter = (coord, level) -> {
        return true;
    };

    //    boolean storeOriginalGeometry = false;
    boolean storeOriginalGeometry = true;
    double freeSpeedFactor = 0.9;
    double adjustCapacityLength = 50.0;
    Map<Long, ProcessedOsmWay> ways;
    Map<Long, ProcessedOsmNode> nodes;
    Map<Long, List<ProcessedOsmWay>> nodeReferences;

    public Network network;

    public Map<String, Double> linkFreeSpeedMap = new ConcurrentHashMap<>();


    final ExecutorService executor = Executors.newWorkStealingPool();

    // private static final String inputFile = "/Users/zhangyuhao/Downloads/hong_kong-latest.osm.pbf";

    private static final String inputFile = "CoreModule/src/main/resources/Graph/hong_kong-latest.osm.pbf";

    // Maximum length for a single link in meters
    private static final double MAX_LINK_LENGTH = 500.0;

    private float speedCoefficient;

    public void handleWay(OsmWay osmWay) {
        Map<String, String> tags = OsmModelUtil.getTagsAsMap(osmWay);
        if (isStreetOfInterest(tags)) {
            LinkProperties linkProperty = (LinkProperties)this.linkProperties.get(tags.get("highway"));
            ProcessedOsmWay processedWay = ProcessedOsmWay.create(osmWay, tags, linkProperty);
            this.ways.put(osmWay.getId(), processedWay);

            for(int i = 0; i < osmWay.getNumberOfNodes(); ++i) {
                long nodeId = osmWay.getNodeId(i);
                ((List)this.nodeReferences.computeIfAbsent(nodeId, (id) -> {
                    return Collections.synchronizedList(new ArrayList());
                })).add(processedWay);
            }

            if (this.ways.size() % 10000 == 0) {
                NumberFormat var10001 = numberFormat;
                log.info("Added " + var10001.format((long)this.ways.size()) + " ways");
            }
        }

    }

    public void handleNode(OsmNode osmNode) {
        if (this.nodeReferences.containsKey(osmNode.getId())) {
            List<ProcessedOsmWay> waysThatReferenceNode = (List)this.nodeReferences.get(osmNode.getId());
            Coord coord = new Coord(osmNode.getLongitude(), osmNode.getLatitude());
            List filteredReferencingLinks;
            if (waysThatReferenceNode.size() <= 1 && !this.isEndNodeOfReferencingLink(osmNode, (ProcessedOsmWay)waysThatReferenceNode.get(0))) {
                filteredReferencingLinks = Collections.emptyList();
            } else {
                filteredReferencingLinks = this.testWhetherReferencingLinksAreInFilter(coord, waysThatReferenceNode);
            }

            ProcessedOsmNode result = new ProcessedOsmNode(osmNode.getId(), filteredReferencingLinks, coord);
            this.nodes.put(result.getId(), result);
            if (this.nodes.size() % 100000 == 0) {
                NumberFormat var10001 = numberFormat;
                log.info("Added " + var10001.format((long)this.nodes.size()) + " nodes");
            }
        }

    }

    private boolean isStreetOfInterest(Map<String, String> tags) {
        return tags.containsKey("highway") && this.linkProperties.containsKey(tags.get("highway"));
    }

    private boolean isEndNodeOfReferencingLink(OsmNode node, ProcessedOsmWay processedOsmWay) {
        return processedOsmWay.getEndNodeId() == node.getId() || processedOsmWay.getStartNode() == node.getId();
    }

    private List<ProcessedOsmWay> testWhetherReferencingLinksAreInFilter(Coord coord, List<ProcessedOsmWay> waysThatReferenceNode) {
        return (List)waysThatReferenceNode.stream().filter((way) -> {
            return this.linkFilter.test(coord, way.getLinkProperties().hierarchyLevel);
        }).collect(Collectors.toList());
    }

    Collection<WaySegment> createWaySegments(ProcessedOsmWay way) {
        List<WaySegment> segments = new ArrayList();
        double segmentLength = 0.0;
        int fromNodeForSegmentIndex = 0;
        try {
            for (int i = 1; i < way.getNodeIds().size(); ++i) {
                ProcessedOsmNode fromNodeForSegment = this.getNodeFromWay(way, fromNodeForSegmentIndex);
                ProcessedOsmNode fromOsmNode = this.getNodeFromWay(way, i - 1);
                ProcessedOsmNode toOsmNode = this.getNodeFromWay(way, i);

                double incrementalDistance = SimUtil.getDistance(fromOsmNode.getCoord(), toOsmNode.getCoord());
                segmentLength += incrementalDistance;

                // Check if accumulated length exceeds MAX_LINK_LENGTH
                if (segmentLength > MAX_LINK_LENGTH) {
                    TLongList nodesForSegment = way.getNodeIds().subList(fromNodeForSegmentIndex, i + 1);
                    WaySegment waySegment = new WaySegment(fromNodeForSegment, toOsmNode, nodesForSegment, segmentLength,
                            way.getLinkProperties(), way.getTags(), way.getId(),
                            way.getId() * 10000L + (long)i - 1L);
                    segments.add(waySegment);
                    segmentLength = 0.0;
                    fromNodeForSegmentIndex = i;
                }
                else if (this.isLoop(fromNodeForSegment, toOsmNode)) {
                    Collection<WaySegment> loopSegments = this.handleLoop(this.nodes, fromNodeForSegment, way, i);
                    segments.addAll(loopSegments);
                    segmentLength = 0.0;
                    fromNodeForSegmentIndex = i;
                } else if (this.isCreateSegment(fromNodeForSegment, toOsmNode, way)) {
                    TLongList nodesForSegment = way.getNodeIds().subList(fromNodeForSegmentIndex, i + 1);
                    WaySegment waySegment = new WaySegment(fromNodeForSegment, toOsmNode, nodesForSegment, segmentLength, way.getLinkProperties(), way.getTags(), way.getId(), way.getId() * 10000L + (long) i - 1L);
                    segments.add(waySegment);
                    segmentLength = 0.0;
                    fromNodeForSegmentIndex = i;
                }
            }

            // Handle the last segment if it hasn't been added yet
            if (segmentLength > 0.0 && fromNodeForSegmentIndex < way.getNodeIds().size() - 1) {
                ProcessedOsmNode fromNodeForSegment = this.getNodeFromWay(way, fromNodeForSegmentIndex);
                ProcessedOsmNode toOsmNode = this.getNodeFromWay(way, way.getNodeIds().size() - 1);
                TLongList nodesForSegment = way.getNodeIds().subList(fromNodeForSegmentIndex, way.getNodeIds().size());
                WaySegment waySegment = new WaySegment(fromNodeForSegment, toOsmNode, nodesForSegment, segmentLength,
                        way.getLinkProperties(), way.getTags(), way.getId(),
                        way.getId() * 10000L + way.getNodeIds().size() - 1L);
                segments.add(waySegment);
            }
        } catch (Exception e) {
            log.error("Error creating way segments for way " + way.getId(), e);
            return new ArrayList<>();
        }
        return segments;
    }

    boolean isOneway(Map<String, String> tags, LinkProperties properties) {
        if (tags.containsKey("oneway")) {
            String tag = (String)tags.get("oneway");
            if (oneWayTags.contains(tag)) {
                return true;
            }

            if (reverseTags.contains(tag) || notOneWayTags.contains(tag)) {
                return false;
            }
        }

        if ("roundabout".equals(tags.get("junction"))) {
            return true;
        } else {
            return properties.oneway;
        }
    }

    private boolean isCreateSegment(ProcessedOsmNode from, ProcessedOsmNode to, ProcessedOsmWay way) {
        if (this.preserveNodeWithId.test(to.getId())) {
            return true;
        } else {
            return (to.isIntersection() || to.getId() == way.getEndNodeId()) && (to.isWayReferenced(way.getId()) || from.isWayReferenced(way.getId()));
        }
    }
    boolean isOnewayReverse(Map<String, String> tags) {
        if (tags.containsKey("oneway")) {
            String tag = (String)tags.get("oneway");
            return !oneWayTags.contains(tag) && !notOneWayTags.contains(tag) ? reverseTags.contains(tag) : false;
        } else {
            return false;
        }
    }

    private ProcessedOsmNode getNodeFromWay(ProcessedOsmWay way, int index) {
        long nodeId = way.getNodeIds().get(index);
        ProcessedOsmNode node = (ProcessedOsmNode)this.nodes.get(nodeId);
        if (node == null) {
            throw new RuntimeException("A node with id: " + nodeId + " was null. Ensure you pass the 'completeWays=yes' argument when executing osmosis commands.");
        } else {
            return node;
        }
    }

    Collection<Link> createLinks(WaySegment segment) {
        LinkProperties properties = segment.getLinkProperties();
        List<Link> result = new ArrayList();
        Node fromNode = this.createNode(segment.getFromNode().getCoord(), segment.getFromNode().getId());
        Node toNode = this.createNode(segment.getToNode().getCoord(), segment.getToNode().getId());
        Link reverseLink;
        if (!this.isOnewayReverse(segment.tags)) {
            reverseLink = this.createLink(fromNode, toNode, segment, Direction.Forward);
            result.add(reverseLink);
        }

        if (!this.isOneway(segment.getTags(), properties)) {
            reverseLink = this.createLink(toNode, fromNode, segment, Direction.Reverse);
            result.add(reverseLink);
        }

        return result;
    }

    private Node createNode(Coord coord, long nodeId) {
        Id<Node> id = Id.createNodeId(nodeId);
        return this.network.getFactory().createNode(id, coord);
    }

    Link createLink(Node fromNode, Node toNode, WaySegment segment, Direction direction) {
        String highwayType = (String)segment.getTags().get("highway");
        LinkProperties properties = segment.getLinkProperties();
        String linkId = direction == Direction.Forward ? segment.getSegmentId() + "f" : segment.getSegmentId() + "r";
        Link link = this.getNetworkFactory().createLink(Id.createLinkId(linkId), fromNode, toNode);
        link.setLength(segment.getLength());
//        link.setFreespeed(Simulator.DEFAULT_SPEED);
        link.setFreespeed(this.getFreespeed(segment.getTags(), link.getLength(), properties));
        // 路网维护一个道路freeSpeed
        linkFreeSpeedMap.put(link.getId().toString(), link.getFreespeed()*speedCoefficient);
        link.setNumberOfLanes(this.getNumberOfLanes(segment.getTags(), direction, properties));
        link.setCapacity(LinkProperties.getLaneCapacity(link.getLength(), properties, this.adjustCapacityLength) * link.getNumberOfLanes());
        link.getAttributes().putAttribute("origid", segment.getOriginalWayId());
        link.getAttributes().putAttribute("type", highwayType);
        link.getAttributes().putAttribute("allowed_speed", this.getMaxSpeed(segment.getTags(), link.getLength(), properties));
        if (this.storeOriginalGeometry && segment.getNodesForSegment().size() > 2) {
            link.getAttributes().putAttribute("origgeom", this.getOriginalGeometry(segment.getNodesForSegment(), direction));
        }

        this.afterLinkCreated.accept(link, segment.getTags(), direction);
        return link;
    }

    private String getOriginalGeometry(TLongList nodeIds, Direction direction) {
        StringBuilder stringBuilder = new StringBuilder();
        int startIndex = direction == Direction.Forward ? 1 : nodeIds.size() - 2;
        int endIndex = direction == Direction.Forward ? nodeIds.size() - 1 : 0;
        int incrementBy = direction == Direction.Forward ? 1 : -1;

        for(int i = startIndex; i != endIndex; i += incrementBy) {
            long id = nodeIds.get(i);
            ProcessedOsmNode node = (ProcessedOsmNode)this.nodes.get(id);
            Coord coord = node.getCoord();
            stringBuilder.append(node.getId());
            stringBuilder.append(",");
            stringBuilder.append(coord.getX());
            stringBuilder.append(',');
            stringBuilder.append(coord.getY());
            stringBuilder.append(' ');
        }

        return stringBuilder.toString();
    }

    private double getNumberOfLanes(Map<String, String> tags, Direction direction, LinkProperties properties) {
        try {
            if (tags.containsKey("lanes")) {
                String directionKey = direction == Direction.Reverse ? "lanes:backward" : "lanes:forward";
                double lanes;
                if (tags.containsKey(directionKey)) {
                    lanes = Double.parseDouble((String)tags.get(directionKey));
                    if (lanes > 0.0) {
                        return lanes;
                    }
                }

                lanes = Double.parseDouble((String)tags.get("lanes"));
                if (!this.isOneway(tags, properties)) {
                    return lanes / 2.0;
                }

                return lanes;
            }
        } catch (NumberFormatException var7) {
            return properties.lanesPerDirection;
        }

        return properties.lanesPerDirection;
    }

    private double getMaxSpeed(Map<String, String> tags, double linkLength, LinkProperties properties) {
        return tags.containsKey("maxspeed") ? this.parseSpeedTag((String)tags.get("maxspeed"), properties) : LinkProperties.calculateSpeedIfNoSpeedTag(linkLength, properties);
    }

    private double parseSpeedTag(String tag, LinkProperties properties) {
        try {
            return tag.endsWith("mph") ? Double.parseDouble(tag.replace("mph", "").trim()) * 1.609344 / 3.6 : Double.parseDouble(tag) / 3.6;
        } catch (NumberFormatException var4) {
            return properties.freespeed;
        }
    }

    private double getFreespeed(Map<String, String> tags, double linkLength, LinkProperties properties) {
        if (tags.containsKey("maxspeed")) {
            double maxSpeed = this.parseSpeedTag((String)tags.get("maxspeed"), properties);
            return LinkProperties.calculateSpeedIfSpeedTag(maxSpeed, this.freeSpeedFactor);
        } else {
            return LinkProperties.calculateSpeedIfNoSpeedTag(linkLength, properties);
        }
    }

    NetworkFactory getNetworkFactory() {
        return this.network.getFactory();
    }


    private boolean isLoop(ProcessedOsmNode fromNode, ProcessedOsmNode toNode) {
        return fromNode.getId() == toNode.getId();
    }

    private Collection<WaySegment> handleLoop(Map<Long, ProcessedOsmNode> nodes, ProcessedOsmNode node, ProcessedOsmWay way, int toNodeIndex) {
        if (!this.includeLinkAtCoordWithHierarchy.test(node.getCoord(), way.getLinkProperties().hierarchyLevel)) {
            return Collections.emptyList();
        } else {
            List<WaySegment> result = new ArrayList();
            ProcessedOsmNode toSegmentNode = node;

            for(int i = toNodeIndex - 1; i > 0; --i) {
                long fromId = way.getNodeIds().get(i);
                ProcessedOsmNode fromSegmentNode = (ProcessedOsmNode)nodes.get(fromId);
                result.add(new WaySegment(fromSegmentNode, toSegmentNode, new TLongArrayList(new long[]{fromSegmentNode.getId(), toSegmentNode.getId()}), CoordUtils.calcEuclideanDistance(fromSegmentNode.getCoord(), toSegmentNode.getCoord()), way.getLinkProperties(), way.getTags(), way.getId(), way.getId() * 10000L + (long)i));
                if (fromId == node.getId()) {
                    break;
                }

                toSegmentNode = fromSegmentNode;
            }

            return result;
        }
    }

    private synchronized void addLinkToNetwork(Link link) {
        if (!this.network.getNodes().containsKey(link.getFromNode().getId())) {
            this.network.addNode(link.getFromNode());
        }

        if (!this.network.getNodes().containsKey(link.getToNode().getId())) {
            this.network.addNode(link.getToNode());
        }

        if (!this.network.getLinks().containsKey(link.getId())) {
            this.network.addLink(link);
        } else {
            log.error("Link id: " + link.getId() + " was already present. This should not happen");
            log.error("The link associated with this id: " + link);
            throw new RuntimeException("Link id: " + link.getId() + " was already present!");
        }
    }

    private void convert() {
        this.ways.values().parallelStream().flatMap((way) -> {
            return this.createWaySegments(way).stream();
        }).flatMap((segment) -> {
            return this.createLinks(segment).stream();
        }).forEach(this::addLinkToNetwork);
    }

    /**
     * New method to split long links into smaller segments
     * This implements a post-processing step after the network is created
     */
    private void splitLongLinks() {
        // FIXME: Link Capacity should be split into segments
        log.info("Starting to split long links...");

        // Get all links that are longer than MAX_LINK_LENGTH
        List<Link> longLinks = new ArrayList<>();
        for (Link link : network.getLinks().values()) {
            if (link.getLength() > MAX_LINK_LENGTH) {
                longLinks.add(link);
            }
        }

        log.info("Found " + longLinks.size() + " links longer than " + MAX_LINK_LENGTH + " meters");

        // Process each long link
        for (Link link : longLinks) {
            splitLink(link);
        }

        log.info("Finished splitting long links. Network now has " + network.getLinks().size() + " links.");
    }

    /**
     * Split a single link into multiple segments, each shorter than MAX_LINK_LENGTH
     */
    private void splitLink(Link link) {
        // Calculate how many segments we need
        int numSegments = (int) Math.ceil(link.getLength() / MAX_LINK_LENGTH);
        double segmentLength = link.getLength() / numSegments;

        Node fromNode = link.getFromNode();
        Node toNode = link.getToNode();

        // Get the original link attributes
        double freespeed = link.getFreespeed();
        double capacity = link.getCapacity();
        double lanes = link.getNumberOfLanes();
        Map<String, Object> attributes = new HashMap<>(link.getAttributes().getAsMap());
        String linkId = link.getId().toString();

        // Store the coordinates for linear interpolation
        Coord fromCoord = fromNode.getCoord();
        Coord toCoord = toNode.getCoord();

        // Create intermediate nodes and links
        List<Node> newNodes = new ArrayList<>();
        newNodes.add(fromNode); // Start with the original from node

        // Create intermediate nodes by linear interpolation
        for (int i = 1; i < numSegments; i++) {
            double fraction = (double) i / numSegments;
            double x = fromCoord.getX() + fraction * (toCoord.getX() - fromCoord.getX());
            double y = fromCoord.getY() + fraction * (toCoord.getY() - fromCoord.getY());

            Coord newCoord = new Coord(x, y);
            // Create a unique ID for the intermediate node
            Id<Node> newNodeId = Id.createNodeId(linkId + "_node_" + i);
            Node newNode = network.getFactory().createNode(newNodeId, newCoord);

            network.addNode(newNode);
            newNodes.add(newNode);
        }

        newNodes.add(toNode); // End with the original to node

        // Create new links between the nodes
        for (int i = 0; i < numSegments; i++) {
            Node segFromNode = newNodes.get(i);
            Node segToNode = newNodes.get(i + 1);

            // Create a unique ID for each new link
            Id<Link> newLinkId = Id.createLinkId(linkId + "_seg_" + i);
            Link newLink = network.getFactory().createLink(newLinkId, segFromNode, segToNode);

            // Set attributes
            newLink.setLength(segmentLength);
            newLink.setFreespeed(freespeed);
            newLink.setCapacity(capacity);
            newLink.setNumberOfLanes(lanes);

            // Copy all attributes from the original link
            for (Map.Entry<String, Object> entry : attributes.entrySet()) {
                newLink.getAttributes().putAttribute(entry.getKey(), entry.getValue());
            }

            // Add a reference to the original link ID
            newLink.getAttributes().putAttribute("split_from", linkId);

            // Add to the free speed map
            linkFreeSpeedMap.put(newLink.getId().toString(), freespeed * speedCoefficient);

            // Add the new link to the network
            network.addLink(newLink);
        }

        // Remove the original link
        network.removeLink(link.getId());
    }

    public Network read(String inputFile) {

        Path path = Paths.get(inputFile);
        System.out.println("Reading OSM file: " + path.toAbsolutePath());

        // initialise collections
        this.ways = new ConcurrentHashMap<>();
        this.nodes = new ConcurrentHashMap<>();
        this.nodeReferences = new ConcurrentHashMap<>();

        try {
            new PbfParser.Builder()
                    .setWaysHandler(this::handleWay)
                    .setExecutor(executor)
                    .build()
                    .parse(path);

            new PbfParser.Builder()
                    .setNodeHandler(this::handleNode)
                    .setExecutor(executor)
                    .build()
                    .parse(path);

            log.info("finished reading nodes");

            this.network = NetworkUtils.createNetwork();
            this.convert();
            this.splitLongLinks();

            return this.network;
        } finally {
            shutdownNetworkV2Executor();
        }
    }

    static class WaySegment {
        private final ProcessedOsmNode fromNode;
        private final ProcessedOsmNode toNode;
        private final double length;
        private final LinkProperties linkProperties;
        private final Map<String, String> tags;
        private final long originalWayId;
        private final long segmentId;
        private final TLongList nodesForSegment;

        public WaySegment(ProcessedOsmNode fromNode, ProcessedOsmNode toNode, TLongList nodesForSegment, double length, LinkProperties linkProperties, Map<String, String> tags, long originalWayId, long segmentId) {
            this.fromNode = fromNode;
            this.toNode = toNode;
            this.length = length;
            this.linkProperties = linkProperties;
            this.tags = tags;
            this.originalWayId = originalWayId;
            this.segmentId = segmentId;
            this.nodesForSegment = nodesForSegment;
        }

        public ProcessedOsmNode getFromNode() {
            return this.fromNode;
        }

        public ProcessedOsmNode getToNode() {
            return this.toNode;
        }

        public double getLength() {
            return this.length;
        }

        public LinkProperties getLinkProperties() {
            return this.linkProperties;
        }

        public Map<String, String> getTags() {
            return this.tags;
        }

        public long getOriginalWayId() {
            return this.originalWayId;
        }

        public long getSegmentId() {
            return this.segmentId;
        }

        public TLongList getNodesForSegment() {
            return this.nodesForSegment;
        }
    }

    public static enum Direction {
        Forward,
        Reverse;

        private Direction() {
        }
    }

    @FunctionalInterface
    public interface AfterLinkCreated {
        void accept(Link var1, Map<String, String> var2, Direction var3);

        default AfterLinkCreated andThen(AfterLinkCreated after) {
            Objects.requireNonNull(after);
            return (link, osmTags, direction) -> {
                this.accept(link, osmTags, direction);
                after.accept(link, osmTags, direction);
            };
        }
    }

    public void shutdownNetworkV2Executor() {
        executor.shutdown();                              // Disable new tasks

        try {
            // Wait a while for existing tasks to terminate
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();                   // Cancel queued tasks

                // Wait a bit longer for tasks to respond to being cancelled
                if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                    System.err.println("NetworkV2 executor did not terminate");
                }
            }
        } catch (InterruptedException ie) {
            // (Re-)Cancel if current thread also interrupted
            executor.shutdownNow();
            // Preserve interrupt status
            Thread.currentThread().interrupt();
        }
    }

    public static void main(String[] args) {
        NetworkV2 networkV2 = new NetworkV2();
        networkV2.read(inputFile);

        // Count links before and after to show the effect of splitting
        int longLinksCount = 0;
        for (Link link : networkV2.network.getLinks().values()) {
            if (link.getLength() > MAX_LINK_LENGTH) {
                longLinksCount++;
            }
        }
        log.info("Network contains " + networkV2.network.getLinks().size() + " links");
        log.info("Number of links still longer than " + MAX_LINK_LENGTH + " meters: " + longLinksCount);

        for (ProcessedOsmWay processedOsmWay: networkV2.ways.values()) {
            if (processedOsmWay.getTags().containsKey("railway")){
                if (processedOsmWay.getTags().get("railway").equals("subway_entrance")){
                    System.out.println(processedOsmWay.getTags());
                }
            }
        }
        TravelTime travelTime = new FreeSpeedTravelTime();
        TravelDisutility travelDisutility = new OnlyTimeDependentTravelDisutility(travelTime);

        LeastCostPathCalculator router = new DijkstraFactory().createPathCalculator(networkV2.network, travelDisutility,
                travelTime);
        LeastCostPathCalculator router2 = new AStarEuclideanFactory().createPathCalculator(networkV2.network, travelDisutility,
                travelTime);
        Node fromNode = networkV2.network.getNodes().get(Id.createNodeId("11170211548"));
        Node toNode = networkV2.network.getNodes().get(Id.createNodeId("316735738"));
        long t1 = System.nanoTime();
        router.calcLeastCostPath(fromNode, toNode, 0, null, null);
        long t2 = System.nanoTime();
        router2.calcLeastCostPath(fromNode, toNode, 0, null, null);
        long t3 = System.nanoTime();
        if (t2-t1 < t3-t2) {
            System.out.println(fromNode);
            System.out.println(toNode);
        }
    }
}