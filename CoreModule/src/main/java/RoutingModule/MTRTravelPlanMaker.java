package RoutingModule;
import EntityModule.Facilities.StationCode;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Getter;
import lombok.Setter;

import java.io.File;
import java.io.IOException;
import java.util.Map;

@Setter
@Getter
public class MTRTravelPlanMaker {
    /**
     * Map of best travel plans from origin station to destination station. Key of outer layer is origin StationCode,
     * and key of the inner map is the destination StationCode.
     */
    private Map<StationCode, Map<StationCode, MTRTravelPlan>> mtrTravelPlanDatabase;

    /**
     * Constructor of MTRTravelPlanMaker, reading in the precomputed travel plans into this.mtrTravelPlanDatabase
     * @param travelPlanDatabaseFilePath file path to precomputed travel plans
     */
    public MTRTravelPlanMaker(String travelPlanDatabaseFilePath){
        try {
            ObjectMapper mapper = new ObjectMapper();
            TypeReference<Map<StationCode, Map<StationCode, MTRTravelPlan>>> typeRef =
                    new TypeReference<Map<StationCode, Map<StationCode, MTRTravelPlan>>>() {
                    };
            File travelPlanDatabaseFile = new File(travelPlanDatabaseFilePath);
            mtrTravelPlanDatabase = mapper.readValue(travelPlanDatabaseFile, typeRef);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    /**
     * Returns the precomputed travel plan given origin station and destination station.
     * @param origin StationCode of origin station
     * @param destination StationCode of destination station
     * @return MTRTravelPlan from origin to destination
     */
    public MTRTravelPlan getTravelPlan(StationCode origin, StationCode destination) {
        Map<StationCode, MTRTravelPlan> allDestinations = mtrTravelPlanDatabase.get(origin);
        if (allDestinations != null) {
            return allDestinations.get(destination);
        } else {
            System.out.println("Origin or destination StationCode is not valid! Origin: "
            + origin + ", destination:" + destination);
            return null;
        }
    }
}
