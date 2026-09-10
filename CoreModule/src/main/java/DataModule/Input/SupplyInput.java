package DataModule.Input;

import EntityModule.Transportation.Car;
import EntityModule.Transportation.VehicleStatus;
import MainFunction.Simulator;
import OSMModule.NetworkV2;
import Utils.SimUtil;
import com.opencsv.CSVReader;
import com.opencsv.exceptions.CsvException;
import org.matsim.api.core.v01.Coord;
import org.matsim.api.core.v01.network.Node;
import org.matsim.core.network.NetworkUtils;

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.*;


/**
 * The type Supply input.
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023 /4/22 17:16
 */

public class SupplyInput {
    public List<Car> loadSupply(String filePath, Properties config, NetworkV2 networkV2) {
        List<Car> vehicles = new ArrayList<>();
        Set<String> sourceDriverIds = new HashSet<>();

        try (FileReader fileReader = new FileReader(filePath);
             CSVReader csvReader = new CSVReader(fileReader)) {
            List<String[]> content = csvReader.readAll();
            boolean firstRow = true; // To skip header row

//            double lngMin = Double.MAX_VALUE;
//            double latMin = Double.MAX_VALUE;
//            double lngMax = Double.MIN_VALUE;
//            double latMax = Double.MIN_VALUE;
            int carId = 1;
            for (String[] row : content) {
                if (firstRow) {
                    firstRow = false;
                    continue;
                }
                /**
                 * 0 - 8 driver_id, start_time, end_time, lng, lat, node_id, grid_id, status, target_loc_lng, 9 - 15
                 * target_loc_lat, target_node_id, target_grid_id, remaining_time, matched_order_id, total_idle_time,
                 * time_to_last_cruising, 16 - 19 current_road_node_index, remaining_time_for_current_node,
                 * itinerary_node_list, itinerary_segment_dis_list
                 */

                Car vehicle = new Car();
                sourceDriverIds.add(row[0]);
                vehicle.setId(carId);
                vehicle.setStartTime(Integer.parseInt(row[1]));
                vehicle.setEndTime(Integer.parseInt(row[2]));
                vehicle.setLng(Double.parseDouble(row[3]));
                vehicle.setLat(Double.parseDouble(row[4]));
                vehicle.setRoadNetworkNodeId(Long.parseLong(row[5]));
                vehicle.setRegionId(SimUtil.getSide(vehicle.getLat(), vehicle.getLng()));
                int simulationStart = Integer.parseInt(config.getProperty("simulation.tInitial"));
                boolean onShiftAtStart = simulationStart >= vehicle.getStartTime()
                        && simulationStart < vehicle.getEndTime();
                vehicle.setVehicleStatus(onShiftAtStart ? VehicleStatus.EMPTY : VehicleStatus.OFFLINE);
                // 初始的时候需要算上司机本身的节点信息
                // A one-node idle itinerary has no links, so its per-link lists stay empty.
                vehicle.setNextNodeIndex(1);
                Coord carCoord = new Coord(vehicle.getLng(), vehicle.getLat());
                Node startNode = NetworkUtils.getNearestNode(networkV2.network, carCoord);
                vehicle.getItineraryNodeIdList().add(startNode);
                vehicle.setNextNodeIndex(1);
                vehicle.setSpeed(Simulator.DEFAULT_SPEED);
                vehicle.setCapacity(4); // TODO: our data does not contain capacity data. assume all taxi capacity is 4.
                // Spread the first cruise decision deterministically across one
                // cruising interval. All taxis remain available for matching;
                // this only avoids 24,000 simultaneous route computations.
                int cruisingInterval = Integer.parseInt(
                        config.getProperty("simulation.cruisingInterval", "600"));
                if (cruisingInterval > 0) {
                    int initialPhase = Math.floorMod(carId, cruisingInterval);
                    vehicle.setCruisingTime(initialPhase - cruisingInterval);
                }

                // Driver data's default itineraryNodeIdList is empty, use the code if needed

                /**
                 * String itineraryNodes = row[18].replaceAll("[\\[\\]\\s]", ""); // Remove brackets and spaces
                 * List<Integer> itineraryNodeIdList = Arrays.stream(itineraryNodes.split(",")) .map(Integer::parseInt)
                 * .collect(Collectors.toList()); vehicle.setItineraryNodeIdList(itineraryNodeIdList);
                 */

                vehicles.add(vehicle);
                carId += 1;
            }
//            System.out.println(lngMin);
//            System.out.println(latMin);
//            System.out.println(lngMax);
//            System.out.println(latMax);

        } catch (IOException | CsvException e) {
            e.printStackTrace();
        }
        System.out.println("Available taxi supply rows = " + vehicles.size());
        System.out.println("Unique source driver_id values = " + sourceDriverIds.size());
        String driverNum = config.getProperty("simulation.driverNum");
        if ("all".equalsIgnoreCase(driverNum)) {
            System.out.println("Loaded taxi vehicles = " + vehicles.size() + " (all supply rows)");
            return vehicles;
        }
        Collections.shuffle(vehicles, new Random(Integer.parseInt(config.getProperty("simulation.sampleSeed"))));
        if (config.getProperty("simulation.sampleByPercentage").equals("on")) {
            int sampleSize = (int) (0.01 * vehicles.size() *
                    Double.parseDouble(config.getProperty("simulation.taxiDriverSamplePercentage")));
            return vehicles.subList(0, Math.min(sampleSize, vehicles.size()));
        } else {
            return vehicles.subList(0, Math.min(
                    Integer.parseInt(config.getProperty("simulation.driverNum")), vehicles.size()));
        }
    }
}
