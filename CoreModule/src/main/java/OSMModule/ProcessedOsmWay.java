package OSMModule;

import com.slimjars.dist.gnu.trove.list.array.TLongArrayList;
import de.topobyte.osm4j.core.model.iface.OsmWay;

import java.util.Map;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/11/25 20:30
 */
public class ProcessedOsmWay {
    private final long id;
    private final TLongArrayList nodeIds;
    private final Map<String, String> tags;
    private final LinkProperties linkProperties;

    public ProcessedOsmWay(long id, TLongArrayList nodeIds, Map<String, String> tags, LinkProperties linkProperties) {
        this.id = id;
        this.nodeIds = nodeIds;
        this.tags = tags;
        this.linkProperties = linkProperties;
    }

    public long getId() {
        return this.id;
    }

    public TLongArrayList getNodeIds() {
        return this.nodeIds;
    }

    public Map<String, String> getTags() {
        return this.tags;
    }

    public LinkProperties getLinkProperties() {
        return this.linkProperties;
    }

    static ProcessedOsmWay create(OsmWay osmWay, Map<String, String> tags, LinkProperties linkProperties) {
        return new ProcessedOsmWay(osmWay.getId(), copyNodeIds(osmWay), tags, linkProperties);
    }

    private static TLongArrayList copyNodeIds(OsmWay osmWay) {
        TLongArrayList result = new TLongArrayList();

        for(int i = 0; i < osmWay.getNumberOfNodes(); ++i) {
            result.add(osmWay.getNodeId(i));
        }

        return result;
    }

    long getEndNodeId() {
        return this.nodeIds.get(this.nodeIds.size() - 1);
    }

    long getStartNode() {
        return this.nodeIds.get(0);
    }
}
