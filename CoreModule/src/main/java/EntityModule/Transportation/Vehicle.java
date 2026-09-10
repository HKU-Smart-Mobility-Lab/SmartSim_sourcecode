package EntityModule.Transportation;


import EntityModule.Demand.Cargo;
import EntityModule.Demand.Passenger;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import org.matsim.api.core.v01.network.Link;
import org.matsim.api.core.v01.network.Node;

import java.util.ArrayList;
import java.util.List;

/**
 * 运输
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/8/9 21:35
 */
@Setter
@Getter
@ToString
public class Vehicle {

    /**
     * id
     */
    private int id = 0;

    /**
     * 区域id
     */
    private int regionId = 0;

    /**
     * 路网节点id
     */
    private long roadNetworkNodeId;

    /**
     * 速度
     */
    private double speed = 0.0;

    /**
     * 容量
     */
    private int capacity = 0;

    /**
     * 乘客信息
     */
    private List<Passenger> passengersList = new ArrayList<>();

    /**
     * 货物清单
     */
    private List<Cargo> cargosList = new ArrayList<>();

    /**
     * 经度
     */
    private double lng = 0.0;

    /**
     * 纬度
     */
    private double lat = 0.0;

    /**
     * 车轨迹的节点id列表
     */
    @ToString.Exclude
    private List<Node> itineraryNodeIdList = new ArrayList<>();

    /**
     * Directed network links for the active itinerary. Link {@code k} connects
     * itinerary node {@code k} to node {@code k + 1}. Keeping the exact links
     * avoids guessing when parallel links connect the same pair of nodes.
     */
    @ToString.Exclude
    private List<Link> itineraryLinkList = new ArrayList<>();

    /**
     * vehicle current network node info
     */
    private Node currentNode;

    /**
     * vehicle current network link info
     */
    private Link currentLink;

}
