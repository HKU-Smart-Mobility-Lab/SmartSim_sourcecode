package OSMModule;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/11/25 21:00
 */
public class LinkProperties {
    public static final int LEVEL_MOTORWAY = 1;
    public static final int LEVEL_TRUNK = 2;
    public static final int LEVEL_PRIMARY = 3;
    public static final int LEVEL_SECONDARY = 4;
    public static final int LEVEL_TERTIARY = 5;
    public static final int LEVEL_UNCLASSIFIED = 6;
    public static final int LEVEL_RESIDENTIAL = 7;
    public static final int LEVEL_LIVING_STREET = 8;
    public static final double DEFAULT_FREESPEED_FACTOR = 0.9;
    public static final double DEFAULT_ADJUST_CAPACITY_LENGTH = 50.0;
    final int hierarchyLevel;
    final double lanesPerDirection;
    final double freespeed;
    final double laneCapacity;
    final boolean oneway;

    public LinkProperties(int hierarchyLevel, double lanesPerDirection, double freespeed, double laneCapacity, boolean oneway) {
        this.hierarchyLevel = hierarchyLevel;
        this.lanesPerDirection = lanesPerDirection;
        this.freespeed = freespeed;
        this.laneCapacity = laneCapacity;
        this.oneway = oneway;
    }

    public int getHierarchyLevel() {
        return this.hierarchyLevel;
    }

    public double getLanesPerDirection() {
        return this.lanesPerDirection;
    }

    public double getFreespeed() {
        return this.freespeed;
    }

    public double getLaneCapacity() {
        return this.laneCapacity;
    }

    public boolean isOneway() {
        return this.oneway;
    }

    static LinkProperties createMotorway() {
        return new LinkProperties(1, 2.0, 33.333333333333336, 2000.0, true);
    }

    static LinkProperties createMotorwayLink() {
        return new LinkProperties(1, 1.0, 22.22222222222222, 1500.0, true);
    }

    static LinkProperties createTrunk() {
        return new LinkProperties(2, 1.0, 22.22222222222222, 2000.0, false);
    }

    static LinkProperties createTrunkLink() {
        return new LinkProperties(2, 1.0, 13.88888888888889, 1500.0, false);
    }

    static LinkProperties createPrimary() {
        return new LinkProperties(3, 1.0, 22.22222222222222, 1500.0, false);
    }

    static LinkProperties createPrimaryLink() {
        return new LinkProperties(3, 1.0, 16.666666666666668, 1500.0, false);
    }

    static LinkProperties createSecondary() {
        return new LinkProperties(4, 1.0, 8.333333333333334, 800.0, false);
    }

    static LinkProperties createSecondaryLink() {
        return new LinkProperties(4, 1.0, 8.333333333333334, 800.0, false);
    }

    static LinkProperties createTertiary() {
        return new LinkProperties(5, 1.0, 6.944444444444445, 600.0, false);
    }

    static LinkProperties createTertiaryLink() {
        return new LinkProperties(5, 1.0, 6.944444444444445, 600.0, false);
    }

    static LinkProperties createUnclassified() {
        return new LinkProperties(6, 1.0, 4.166666666666667, 600.0, false);
    }

    static LinkProperties createResidential() {
        return new LinkProperties(7, 1.0, 4.166666666666667, 600.0, false);
    }

    static LinkProperties createLivingStreet() {
        return new LinkProperties(8, 1.0, 2.7777777777777777, 300.0, false);
    }

    public static Map<String, LinkProperties> createLinkProperties() {
        ConcurrentMap<String, LinkProperties> result = new ConcurrentHashMap();
        result.put("motorway", createMotorway());
        result.put("motorway_link", createMotorwayLink());
        result.put("trunk", createTrunk());
        result.put("trunk_link", createTrunkLink());
        result.put("primary", createPrimary());
        result.put("primary_link", createPrimaryLink());
        result.put("secondary", createSecondary());
        result.put("secondary_link", createSecondaryLink());
        result.put("tertiary", createTertiary());
        result.put("tertiary_link", createTertiaryLink());
        result.put("unclassified", createUnclassified());
        result.put("residential", createResidential());
        result.put("living_street", createLivingStreet());
        return result;
    }

    public static double getLaneCapacity(double linkLength, LinkProperties properties) {
        return getLaneCapacity(linkLength, properties, 50.0);
    }

    public static double getLaneCapacity(double linkLength, LinkProperties properties, double adjustCapacityLength) {
        double capacityFactor = linkLength < adjustCapacityLength ? 2.0 : 1.0;
        return properties.laneCapacity * capacityFactor;
    }

    public static double calculateSpeedIfSpeedTag(double maxSpeed, double freeSpeedFactor) {
        double urbanSpeedFactor = maxSpeed < 14.166666666666666 ? freeSpeedFactor : 1.0;
        return maxSpeed * urbanSpeedFactor;
    }

    public static double calculateSpeedIfSpeedTag(double maxSpeed) {
        return calculateSpeedIfSpeedTag(maxSpeed, 0.9);
    }

    public static double calculateSpeedIfNoSpeedTag(double linkLength, LinkProperties properties) {
        return properties.hierarchyLevel > 1 && properties.hierarchyLevel <= 5 && linkLength <= 300.0 ? 2.7778 + (properties.freespeed - 2.7778) / 300.0 * linkLength : properties.freespeed;
    }
}
