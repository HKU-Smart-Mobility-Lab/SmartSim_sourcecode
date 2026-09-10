package Utils;

import EntityModule.Facilities.BusNetwork;
import EntityModule.Transportation.Bus;
import EntityModule.Transportation.Car;
import EntityModule.Transportation.PrivateCar;
import lombok.Getter;
import java.util.TreeMap;

import java.io.*;
import java.util.*;

/**
 * EmissionCalculator - Calculates vehicle emissions based on speed and vehicle type
 * Integrates with the SmartSimLauncher to track emissions during simulation
 */
@Getter
public class EmissionCalculator {
    // Store emission factors by: Pollutant -> Speed -> VehicleType -> EmissionFactor
    private Map<String, Map<Integer, Map<String, Double>>> emissionFactors;

    // Track accumulated emissions: TimeWindow -> Pollutant -> VehicleType -> TotalEmission
    private Map<Integer, Map<String, Map<String, Double>>> timeWindowEmissions;

    // Store previous vehicle speeds for emission calculation
    private Map<String, Integer> previousVehicleSpeeds;

    // Vehicle type mapping constants
    private static final String PRIVATE_CAR = "private_car";
    private static final String TAXI = "taxi";
    private static final String BUS = "bus";

    // Supported pollutant types
    private static final List<String> POLLUTANTS = Arrays.asList("VOC", "CO", "NOx", "CO2", "NO2", "PM2.5");

    // Number of time windows for emission tracking
    private static final int TIME_WINDOWS = 24;

    /**
     * Initialize the emission calculator with data from CSV file
     * @param csvFilePath Path to the emission factors CSV file
     */
    public EmissionCalculator(String csvFilePath) {
        emissionFactors = new HashMap<>();
        timeWindowEmissions = new HashMap<>();
        previousVehicleSpeeds = new HashMap<>();

        // Initialize time window tracking
        for (int i = 0; i < TIME_WINDOWS; i++) {
            Map<String, Map<String, Double>> pollutantMap = new HashMap<>();
            for (String pollutant : POLLUTANTS) {
                Map<String, Double> vehicleMap = new HashMap<>();
                vehicleMap.put(PRIVATE_CAR, 0.0);
                vehicleMap.put(TAXI, 0.0);
                vehicleMap.put(BUS, 0.0);
                pollutantMap.put(pollutant, vehicleMap);
            }
            timeWindowEmissions.put(i, pollutantMap);
        }

        loadEmissionFactors(csvFilePath);
    }

    /**
     * Load emission factors from CSV file
     * @param csvFilePath Path to the CSV file containing emission data
     */
    private void loadEmissionFactors(String csvFilePath) {
        try (BufferedReader br = new BufferedReader(new FileReader(csvFilePath))) {
            // Skip header
            String line = br.readLine();

            // Initialize structure for each pollutant
            for (String pollutant : POLLUTANTS) {
                emissionFactors.put(pollutant, new HashMap<>());
            }

            // Parse data lines
            while ((line = br.readLine()) != null) {
                String[] values = line.split(",");
                if (values.length < 6) {
                    continue; // Skip malformed lines
                }

                try {
                    int speed = Integer.parseInt(values[0].trim());
                    String pollutant = values[1].trim();

                    // Skip if not a tracked pollutant
                    if (!POLLUTANTS.contains(pollutant)) {
                        continue;
                    }

                    // Get emission factors for each vehicle type
                    double privateCar = Double.parseDouble(values[3].trim());
                    double taxi = Double.parseDouble(values[4].trim());
                    double bus = Double.parseDouble(values[5].trim());

                    // Create speed entry if it doesn't exist
                    Map<Integer, Map<String, Double>> pollutantMap = emissionFactors.get(pollutant);
                    if (!pollutantMap.containsKey(speed)) {
                        pollutantMap.put(speed, new HashMap<>());
                    }

                    // Store emission factors by vehicle type
                    Map<String, Double> vehicleMap = pollutantMap.get(speed);
                    vehicleMap.put(PRIVATE_CAR, privateCar);
                    vehicleMap.put(TAXI, taxi);
                    vehicleMap.put(BUS, bus);

                } catch (NumberFormatException e) {
                    System.err.println("Error parsing emission data: " + e.getMessage());
                }
            }
        } catch (IOException e) {
            System.err.println("Failed to read emission data: " + e.getMessage());
        }
    }

    /**
     * Update emission tracking when vehicle speeds are updated
     * @param vehicles List of taxi/private cars
     * @param busNetwork Bus network containing buses
     * @param privateCars List of private cars
     * @param currentTime Current simulation time
     * @param timeWindow Current time window (0-23)
     */
    public void calculateEmissions(List<Car> vehicles, BusNetwork busNetwork,
                                   List<PrivateCar> privateCars, int currentTime, int timeWindow) {
        if (timeWindow >= TIME_WINDOWS) {
            timeWindow = TIME_WINDOWS - 1; // Cap at max window
        }

        // Calculate emissions for taxis
        for (Car vehicle : vehicles) {
            calculateTaxiEmission(vehicle, currentTime, timeWindow);
        }

        // Calculate emissions for private cars
        for (PrivateCar privateCar : privateCars) {
            calculatePrivateCarEmission(privateCar, currentTime, timeWindow);
        }

        // Calculate emissions for buses
        Map<String, ArrayDeque<Bus>> runningBuses = busNetwork.getRunningBuses();
        for (Map.Entry<String, ArrayDeque<Bus>> routeEntry : runningBuses.entrySet()) {
            for (Bus bus : routeEntry.getValue()) {
                calculateBusEmission(bus, currentTime, timeWindow);
            }
        }
    }

    /**
     * Calculate emissions for a taxi
     */
    private void calculateTaxiEmission(Car taxi, int currentTime, int timeWindow) {
        String vehicleId = String.valueOf(taxi.getId());
        int currentSpeed = (int) taxi.getSpeed();

        // Skip if vehicle is not moving
        if (currentSpeed <= 0) {
            // Record current speed for next calculation
            previousVehicleSpeeds.put(vehicleId, 0);
            return;
        }

        // Check if we have a previous speed record
        if (!previousVehicleSpeeds.containsKey(vehicleId)) {
            // First time seeing this vehicle, just record speed for next time
            previousVehicleSpeeds.put(vehicleId, currentSpeed);
            return;
        }

        int prevSpeed = previousVehicleSpeeds.get(vehicleId);

        // Calculate time vehicle was active in the current period
        double startTime = taxi.getStartTime();
        double runningTime;

        // Use simulation time step or a fixed value representing the time increment
        double timeStep = 1.0; // Adjust based on your simulation's time step

        if (startTime < 0 || startTime <= (currentTime - timeStep)) {
            // Vehicle was active for the entire time step
            runningTime = timeStep;
        } else {
            // Vehicle started during this time step
            runningTime = currentTime - startTime;
            // Ensure reasonable values
            if (runningTime > timeStep) runningTime = timeStep;
            if (runningTime < 0.0) runningTime = 0.0;
        }

        // Calculate distance traveled during this period (in km if speed is km/h)
        double distance = prevSpeed * runningTime; // Convert speed to km/sec and multiply by time

        // Calculate emissions based on previous speed (which was active during this period)
        for (String pollutant : POLLUTANTS) {
            // Get closest speed data
            int closestSpeed = getClosestSpeed(prevSpeed, pollutant);
            if (closestSpeed < 0) continue; // No data for this speed

            // Get emission factor (g/km) and calculate emission (g)
            double emissionFactor = emissionFactors.get(pollutant).get(closestSpeed).get(TAXI);
            double emission = emissionFactor * distance;

            // Add to accumulated emissions for this time window
            Map<String, Double> vehicleEmissions = timeWindowEmissions.get(timeWindow).get(pollutant);
            vehicleEmissions.put(TAXI, vehicleEmissions.get(TAXI) + emission);
        }

        // Update previous speed for next calculation
        previousVehicleSpeeds.put(vehicleId, currentSpeed);
    }

    /**
     * Calculate emissions for a private car
     */
    private void calculatePrivateCarEmission(PrivateCar privateCar, int currentTime, int timeWindow) {
        String vehicleId = String.valueOf(privateCar.getId());
        int currentSpeed = (int) privateCar.getSpeed();

        // Skip if vehicle is not moving
        if (currentSpeed <= 0) {
            // Record current speed for next calculation
            previousVehicleSpeeds.put(vehicleId, 0);
            return;
        }

        // Check if we have a previous speed record
        if (!previousVehicleSpeeds.containsKey(vehicleId)) {
            // First time seeing this vehicle, just record speed for next time
            previousVehicleSpeeds.put(vehicleId, currentSpeed);
            return;
        }

        int prevSpeed = previousVehicleSpeeds.get(vehicleId);

        // Calculate time vehicle was active in the current period
        double startTime = privateCar.getStartTime();
        double runningTime;

        // Use simulation time step or a fixed value representing the time increment
        double timeStep = 1.0; // Adjust based on your simulation's time step

        if (startTime < 0 || startTime <= (currentTime - timeStep)) {
            // Vehicle was active for the entire time step
            runningTime = timeStep;
        } else {
            // Vehicle started during this time step
            runningTime = currentTime - startTime;
            // Ensure reasonable values
            if (runningTime > timeStep) runningTime = timeStep;
            if (runningTime < 0.0) runningTime = 0.0;
        }

        // Calculate distance traveled during this period (in km if speed is km/h)
        double distance = prevSpeed * runningTime; // Convert speed to km/sec and multiply by time

        // Calculate emissions based on previous speed (which was active during this period)
        for (String pollutant : POLLUTANTS) {
            // Get closest speed data
            int closestSpeed = getClosestSpeed(prevSpeed, pollutant);
            if (closestSpeed < 0) continue; // No data for this speed

            // Get emission factor (g/km) and calculate emission (g)
            double emissionFactor = emissionFactors.get(pollutant).get(closestSpeed).get(PRIVATE_CAR);
            double emission = emissionFactor * distance;

            // Add to accumulated emissions for this time window
            Map<String, Double> vehicleEmissions = timeWindowEmissions.get(timeWindow).get(pollutant);
            vehicleEmissions.put(PRIVATE_CAR, vehicleEmissions.get(PRIVATE_CAR) + emission);
        }

        // Update previous speed for next calculation
        previousVehicleSpeeds.put(vehicleId, currentSpeed);
    }

    /**
     * Calculate emissions for a bus
     */
    private void calculateBusEmission(Bus bus, int currentTime, int timeWindow) {
        String vehicleId = String.valueOf(bus.getId());
        int currentSpeed = (int) bus.getSpeed();

        // Skip if vehicle is not moving
        if (currentSpeed <= 0) {
            // Record current speed for next calculation
            previousVehicleSpeeds.put(vehicleId, 0);
            return;
        }

        // Check if we have a previous speed record
        if (!previousVehicleSpeeds.containsKey(vehicleId)) {
            // First time seeing this vehicle, just record speed for next time
            previousVehicleSpeeds.put(vehicleId, currentSpeed);
            return;
        }

        int prevSpeed = previousVehicleSpeeds.get(vehicleId);

        // Calculate time vehicle was active in the current period
        double startTime = bus.getStartTime();
        double runningTime;

        // Use simulation time step or a fixed value representing the time increment
        double timeStep = 1.0; // Adjust based on your simulation's time step

        if (startTime < 0 || startTime <= (currentTime - timeStep)) {
            // Vehicle was active for the entire time step
            runningTime = timeStep;
        } else {
            // Vehicle started during this time step
            runningTime = currentTime - startTime;
            // Ensure reasonable values
            if (runningTime > timeStep) runningTime = timeStep;
            if (runningTime < 0.0) runningTime = 0.0;
        }

        // Calculate distance traveled during this period (in km if speed is km/h)
        double distance = prevSpeed * runningTime; // Convert speed to km/sec and multiply by time

        // Calculate emissions based on previous speed (which was active during this period)
        for (String pollutant : POLLUTANTS) {
            // Get closest speed data
            int closestSpeed = getClosestSpeed(prevSpeed, pollutant);
            if (closestSpeed < 0) continue; // No data for this speed

            // Get emission factor (g/km) and calculate emission (g)
            double emissionFactor = emissionFactors.get(pollutant).get(closestSpeed).get(BUS);
            double emission = emissionFactor * distance;

            // Add to accumulated emissions for this time window
            Map<String, Double> vehicleEmissions = timeWindowEmissions.get(timeWindow).get(pollutant);
            vehicleEmissions.put(BUS, vehicleEmissions.get(BUS) + emission);
        }

        // Update previous speed for next calculation
        previousVehicleSpeeds.put(vehicleId, currentSpeed);
    }

    /**
     * Find the closest speed in our data to the vehicle's actual speed
     */
    private int getClosestSpeed(int speed, String pollutant) {
        Map<Integer, Map<String, Double>> speedMap = emissionFactors.get(pollutant);
        if (speedMap == null || speedMap.isEmpty()) {
            return -1;
        }

        // If exact speed exists, use it
        if (speedMap.containsKey(speed)) {
            return speed;
        }

        // Otherwise find closest
        int closestSpeed = -1;
        int minDifference = Integer.MAX_VALUE;

        for (int dataSpeed : speedMap.keySet()) {
            int difference = Math.abs(dataSpeed - speed);
            if (difference < minDifference) {
                minDifference = difference;
                closestSpeed = dataSpeed;
            }
        }

        return closestSpeed;
    }

    /**
     * Write emission data to JSON file
     * @param jsonFilePath Path to output JSON file
     */
    public void writeEmissionsToJson(String jsonFilePath) {
        try (FileWriter writer = new FileWriter(jsonFilePath)) {
            writer.write("{\n  \"emissions\": {\n");

            // For each pollutant
            int pollutantIndex = 0;
            for (String pollutant : POLLUTANTS) {
                writer.write("    \"" + pollutant + "\": {\n");

                // For each vehicle type
                int vehicleIndex = 0;
                String[] vehicleTypes = {PRIVATE_CAR, TAXI, BUS};
                for (String vehicleType : vehicleTypes) {
                    writer.write("      \"" + vehicleType + "\": {\n");

                    // For each time window
                    for (int window = 0; window < TIME_WINDOWS; window++) {
                        double emission = timeWindowEmissions.get(window).get(pollutant).get(vehicleType);
                        writer.write("        \"" + (window + 1) + "\": " + emission);

                        if (window < TIME_WINDOWS - 1) {
                            writer.write(",\n");
                        } else {
                            writer.write("\n");
                        }
                    }

                    writer.write("      }");
                    if (vehicleIndex < vehicleTypes.length - 1) {
                        writer.write(",");
                    }
                    writer.write("\n");
                    vehicleIndex++;
                }

                writer.write("    }");
                if (pollutantIndex < POLLUTANTS.size() - 1) {
                    writer.write(",");
                }
                writer.write("\n");
                pollutantIndex++;
            }

            writer.write("  }\n}");
        } catch (IOException e) {
            System.err.println("Error writing emissions data to file: " + e.getMessage());
        }
    }

    /**
     * Get emission data in a format ready for JSON integration
     * @return Map containing organized emission data
     */
    public Map<String, Map<String, Map<String, Double>>> getEmissionData() {
        Map<String, Map<String, Map<String, Double>>> result = new HashMap<>();

        // For each pollutant
        for (String pollutant : POLLUTANTS) {
            Map<String, Map<String, Double>> pollutantData = new HashMap<>();

            // For each vehicle type
            String[] vehicleTypes = {PRIVATE_CAR, TAXI, BUS};
            for (String vehicleType : vehicleTypes) {
                // Use TreeMap to ensure keys are sorted numerically
                Map<String, Double> timeWindowData = new TreeMap<>(Comparator.comparingInt(Integer::parseInt));

                // For each time window
                for (int window = 0; window < TIME_WINDOWS; window++) {
                    double emission = timeWindowEmissions.get(window).get(pollutant).get(vehicleType);
                    timeWindowData.put(String.valueOf(window + 1), emission);
                }

                pollutantData.put(vehicleType, timeWindowData);
            }

            result.put(pollutant, pollutantData);
        }

        return result;
    }
}