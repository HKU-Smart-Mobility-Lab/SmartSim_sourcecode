# SmartSim

A multimodal transport simulator for **taxi, private car, bus, and metro**, with shared road congestion and hourly link-flow recording.

[Code structure](#1-code-structure) · [Link speed](#2-link-level-average-speed-calculation) · [Hong Kong experiment](#3-hong-kong-hourly-link-traffic-flow) · [Minimal startup](#4-minimal-startup)

## 1. Code structure

<p align="center">
  <img src="docs/images/code-structure.png" alt="SmartSim architecture: simulator engine, data, entities, simulation, routing, OSM, pricing and utilities" width="760">
</p>

The engine loads demand and supply, builds transport networks, assigns routes, and advances vehicles and passengers through time. Taxi, private car, and bus share the road network; metro has its own station and train network.

| Location under `CoreModule/src/main/java/` | Responsibility |
| --- | --- |
| `MainFunction/` | `SmartSimLauncher` initializes and runs the simulation; `Simulator` manages road traffic. |
| `DataModule/` | Demand and supply loading, generation helpers, and transit statistics. |
| `EntityModule/` | Passengers, vehicles, stations, bus and metro networks. |
| `ServiceModule/` | Taxi matching support, private-car creation, routing, and vehicle state updates. |
| `RoutingModule/`, `router/` | Travel plans, matching algorithms, shortest-path calculation, and transit-plan lookup. |
| `OSMModule/` | OSM PBF import and construction of directed road links. |
| `PricingModule/`, `Utils/` | Fares, shared speed updates, emissions, link-flow and taxi KPI recording. |

Configuration and network resources live in [`CoreModule/src/main/resources/`](CoreModule/src/main/resources/). Plotting and validation scripts live in [`analysis/`](analysis/).

## 2. Link level average speed calculation

<p align="center">
  <img src="docs/images/link-speed-calculation.png" alt="Occupied links receive a congestion-dependent speed shared by taxi, private car and bus; empty links use free-flow speed" width="700">
</p>

At each `simulation.speedUpdateInterval`, the active launcher calls [`SimUtil.speedUpdate()`](CoreModule/src/main/java/Utils/SimUtil.java). It restores each link's free-flow speed, counts vehicles on occupied links, and assigns a common updated speed to the link and its vehicles. Empty links retain free-flow speed.

With `simulation.useBPRSpeedCalculation=off`, the default rule is:

$$
N_{\mathrm{eq}} = N_{\mathrm{taxi}} + N_{\mathrm{private}} + 2N_{\mathrm{bus}},
\qquad
v_l = \max\!\left(v_l^{\mathrm{free}}\left(1-\frac{5.1N_{\mathrm{eq}}}{L_l}\right),\,1\right).
$$

Here, $L_l$ is link length in metres, 5.1 m is the reference car length, and speeds are in **m/s**. The lower bound is **1 m/s**, not 1 km/h. The current shared update uses a fixed bus weight of 2; changing `simulation.bus.busSpeedCalculationWeight` does not change that call. This is an occupancy-based common speed, rather than an arithmetic average of observed vehicle speeds. Metro trains do not contribute to road-link occupancy.

Setting `simulation.useBPRSpeedCalculation=on` selects the alternative implementation in `SimUtil.speedCalBPR()`, with coefficients 0.15 and 4.0. The figure illustrates the shared-link update mechanism; it does not select between the two formulas.

## 3. Hong Kong hourly link traffic flow

<p align="center">
  <img src="docs/images/hong-kong-hourly-link-flow.png" alt="Representative Hong Kong simulated hourly link flows at 03:00–04:00, 09:00–10:00, 14:00–15:00 and 19:00–20:00" width="800">
</p>

Representative output from the Hong Kong experiment, showing four one-hour windows. Each directed link is coloured by **vehicle-link crossings per hour**, with a shared colour scale capped at 3,000; grey indicates zero flow. Panel totals sum crossings across links, so one vehicle can contribute to multiple links. These are simulated flows, not observed traffic counts or instantaneous link occupancy.

Enable the recorder in `config.properties`:

```properties
log.linkFlow=on
log.linkFlow.directory=Output/
log.linkFlow.filename=hourly_link_flow.csv
```

[`LinkFlowRecorder`](CoreModule/src/main/java/Utils/LinkFlowRecorder.java) aggregates crossings by hour, directed link, and vehicle class. Iteration 0 writes `CoreModule/src/main/resources/Output/0-hourly_link_flow.csv`. The plotting script excludes unresolved links and supports `all`, `taxi`, `private_car`, and `bus`:

```bash
python -m pip install numpy pandas pillow
python analysis/plot_hourly_link_flow.py --input CoreModule/src/main/resources/Output/0-hourly_link_flow.csv --hours 3 9 14 19 --vehicle-class all --cap 3000 --no-basemap
```

To include a geographic background as in the figure, replace `--no-basemap` with `--basemap /path/to/local-basemap.geojson`; see the [basemap source notes](analysis/basemaps/README.md). Experiment demand, new basemap datasets, and raw output files are not bundled with this README. The figure is a representative result; the small startup examples below do not reproduce its full-day traffic volumes.

## 4. Minimal startup

### Entry point and working directory

Use **JDK 17** and Maven, with `JAVA_HOME` pointing to the JDK. The headless entry point is [`MainFunction.SmartSimLauncher.main()`](CoreModule/src/main/java/MainFunction/SmartSimLauncher.java). Run from the **repository root**: it resolves `CoreModule/src/main/resources/`, then uses that directory as the resource root. All configured input paths below are relative to it.

Start from the complete [`config.properties`](CoreModule/src/main/resources/config.properties), retain its other keys, and edit the values shown below. Create writable `Output/`, `Demand/`, and `Supply/` directories under the resource root. With the required inputs prepared:

```bash
# Run from the directory containing README.md and CoreModule/.
mvn -f CoreModule/pom.xml -DskipTests compile
mvn -f CoreModule/pom.xml -Dexec.mainClass=MainFunction.SmartSimLauncher -Dexec.classpathScope=runtime org.codehaus.mojo:exec-maven-plugin:3.1.0:java
```

In an IDE, run the same class with the repository root as the working directory. The legacy [`Main.java`](CoreModule/src/main/java/Main.java) flow is not the launcher documented here. Large Hong Kong runs need additional JVM heap, set through `MAVEN_OPTS`; [`run_full_validation.ps1`](run_full_validation.ps1) is the existing Windows full-validation runner, with stricter checks than these small examples.

### Shared startup requirements

**The current launcher always constructs both `BusNetwork` and `MTRNetwork`, even when transit is off.** It also loads the taxi supply file, the shared taxi/private demand file, bus input helpers, and the emission table. Mode switches control demand and simulation steps; they do not remove these initialization dependencies.

| Resource | Config key / preparation |
| --- | --- |
| Routable road network | `file.roadnetwork`: OSM `.osm.pbf`. The tracked Hong Kong network is `Graph/hong_kong-latest.osm.pbf`. Use coordinates and node identifiers consistent with this network. |
| Taxi/private demand | `file.taxi.request`: JSON in the schema below. Use `{}` if both modes have no demand. |
| Taxi supply | `file.taxi.driver`: CSV with a header and six positional columns below. A header-only file is sufficient when no taxis are requested. |
| Bus network and schedule | Retain the bus topology, station names, route IDs, route XML directory, and a headway CSV described below. Use `{}` for the bus demand file when bus demand is off. |
| Metro network and routing | Retain the six `file.mtr.*` resources listed below. Use the tracked Hong Kong files, including the precomputed passenger plans. |
| Emission factors | Retain the tracked `file.emissionTable=emission_factor.csv`; the calculator loads it even with emission logging off. |
| Output directory | A writable `Output/` directory for the enabled recorders. |

`SimUtil` creates a MongoDB client during initialization. A populated MongoDB route collection is needed when bus OD records are actually processed; taxi/private-only runs with transit off do not query bus plans. Do not treat a logged input exception as evidence that a missing file is supported.

For a short run, override these values in the existing config:

```properties
simulation.tInitial=0
simulation.tEnd=3600
simulation.deltaT=5
simulation.speedUpdateInterval=60
simulation.sampleByPercentage=off
simulation.sampleSeed=42
simulation.driverNum=all
simulation.taxiOrderSampleSize=all
simulation.privateOrderSampleSize=all
simulation.multimodal.transit=off
simulation.multimodal.busDemand=off
simulation.multimodal.mtrDemand=off
simulation.cruising=false
log.emission=off
```

Use `tInitial=0` for these examples: several internal network clocks initialize at zero. Times are seconds from the simulation day's start. The launcher currently executes one iteration in `main()`.

| Demand to exercise | `driverNum` | `taxiOrderSampleSize` | `privateOrderSampleSize` | `transit` | `busDemand` | `mtrDemand` |
| --- | --- | --- | --- | --- | --- | --- |
| Taxi | `all` | `all` | `0` | `off` | `off` | `off` |
| Private car | `0` | `0` | `all` | `off` | `off` | `off` |
| Bus passengers | `0` | `0` | `0` | `on` | `on` | `off` |
| Metro passengers | `0` | `0` | `0` | `on` | `off` | `on` |

The last three columns abbreviate `simulation.multimodal.*`; the sample-size columns abbreviate `simulation.*`. Keep `simulation.sampleByPercentage=off` for this table. With transit on, **both buses and trains are dispatched**, even if one mode's passenger demand is off. These rows isolate passenger demand, not the transit vehicle networks.

### Taxi — demand plus a driver fleet

Minimum mode-specific input: at least one taxi request, one on-shift driver, and reachable pickup/drop-off locations on the road network. The flow is [`DemandInput`](CoreModule/src/main/java/DataModule/Input/DemandInput.java) + [`SupplyInput`](CoreModule/src/main/java/DataModule/Input/SupplyInput.java) → matching → [`TaxiCarService`](CoreModule/src/main/java/ServiceModule/TaxiCarService.java). Road routes are calculated in Java; no taxi shortest-path database is required.

```properties
file.taxi.request=Demand/minimal_requests.json
file.taxi.driver=Supply/minimal_taxis.csv
file.roadnetwork=Graph/hong_kong-latest.osm.pbf
simulation.matchingRadius=3000
simulation.maxWaitingTime=600
```

The demand JSON groups requests by departure time. Each row has **10 fields**, in this order:

```text
[order_id, origin_node_id, origin_lat, origin_lng,
 destination_node_id, destination_lat, destination_lng,
 trip_distance, start_time, mode]
```

Schema example for `Demand/minimal_requests.json`:

```json
{
  "5": [
    [1, 1001, 22.2828, 114.1504, 1002, 22.2844, 114.1627, 0.0, 5, "Taxi"]
  ]
}
```

`1001` and `1002` are illustrative: replace them and the coordinates with valid locations in your imported road network. Use integer order IDs and start times, and decimal latitude/longitude values. The loader reads the row's `start_time`; keep it consistent with the outer key. Use unique order IDs and departures on the `deltaT` grid inside the run window. The `mode` string is case-sensitive.

The supply reader skips the first row and reads only the first six columns, positionally. Example for `Supply/minimal_taxis.csv`:

```csv
driver_id,start_time,end_time,lng,lat,node_id
1,0,3600,114.1504,22.2828,1001
```

The driver is active for `start_time <= t < end_time`. Its initial location is snapped to the nearest network node. For a useful small test, place the driver near the pickup and ensure pickup and destination have a connected road path. Use a header-only version of this file when disabling taxis.

### Private car — shared demand, vehicles created per trip

Minimum mode-specific input: one request labelled **`Private Vehicle`** in the same `file.taxi.request` JSON. There is no separate private-car supply file: [`Simulator.handlePrivateOrder()`](CoreModule/src/main/java/MainFunction/Simulator.java) creates a car for each admitted private trip, and [`PrivateCarService`](CoreModule/src/main/java/ServiceModule/PrivateCarService.java) computes its road path.

```json
{
  "5": [
    [2, 1001, 22.2828, 114.1504, 1002, 22.2844, 114.1627, 0.0, 5, "Private Vehicle"]
  ]
}
```

Apply the private-car row in the mode table and retain a header-only taxi supply CSV. The same location, type, and time rules as taxi apply. Routing snaps the origin and destination coordinates to network nodes; a trip needs a nonempty connected path. Private-car shortest paths are calculated at runtime, without MongoDB.

### Bus — network, timetable, demand, and two routing layers

Minimum mode-specific input: a directed route with at least two distinct, road-connected stops; a headway schedule; one passenger OD record; and a matching passenger plan in MongoDB. Keep stop names and route IDs identical across every file.

| Config key | Required content |
| --- | --- |
| `file.bus.networkTopology` | `Graph/Bus/bus_network_graph_distance.json`: `nodes` with `id`, `lat`, `lng`; directed `links` with `source`, `target`, `routes`, `distance` for offline passenger routing. Runtime station loading reads `nodes`. |
| `file.bus.busStationNames` | `Graph/Bus/bus_station_names.txt`: one exact stop name per line. |
| `file.bus.busRouteIds` | `Graph/Bus/bus_route_ids.txt`: one directed route ID per line. |
| `file.bus.busRouteDirectory` | `Graph/Bus/BusRoutes`: XML route definitions with ordered stops. |
| `file.bus.busHeadway` | `Supply/bus_hourly_headway.csv`: a `headway` column containing integer **minutes**, with rows ordered from hour 0 and covering every simulated hour (24 rows for a full day). The current schedule is shared across routes. |
| `file.bus.busPassengerInput` | `Demand/bus_minimal.json`: departure-second keys and arrays of `[origin_stop, destination_stop]`. |

Examples use fictional `Stop A`, `Stop B`, and `DEMO_OUT`; replace them consistently, including topology coordinates on your network:

```xml
<Route ID="DEMO_OUT">
  <Station><name_en>Stop A</name_en></Station>
  <Station><name_en>Stop B</name_en></Station>
</Route>
```

```json
{"nodes": [{"id": "Stop A", "lat": "22.2828", "lng": "114.1504"}, {"id": "Stop B", "lat": "22.2844", "lng": "114.1627"}], "links": [{"source": "Stop A", "target": "Stop B", "routes": ["DEMO_OUT"], "distance": 1500}]}
```

```json
{"5": [["Stop A", "Stop B"]]}
```

For a constant 15-minute headway, write a CSV header `headway` followed by **24 rows of `15`**. The initial bus dispatch countdown is separately fixed at 900 seconds in [`BusFactory`](CoreModule/src/main/java/EntityModule/Transportation/BusFactory.java), so the one-hour startup window allows the first bus to depart.

**1. Precompute passenger routing and load MongoDB.** The current code queries `mongodb://localhost:27016`, database **`bus_least_interchange`**, collection **`plan`**; these names are hard-coded in [`SimUtil`](CoreModule/src/main/java/Utils/SimUtil.java), not config keys. Starting an empty MongoDB instance is insufficient.

Build directed passenger paths from the route/stop graph offline. For a least-interchange plan, search with the current route included in the state and minimize transfers; distance can be a secondary criterion. Collapse each uninterrupted ride into a leg. Export the origin, transfer stops, and destination as `path`, with one nonempty list of eligible directed route IDs per leg in `routes`. Do not export every intermediate stop as a transfer. A direct-ride document is:

```json
{"from_to": "Stop A-->Stop B", "source": "Stop A", "target": "Stop B", "path": ["Stop A", "Stop B"], "routes": [["DEMO_OUT"]]}
```

Prepare one such document per demanded OD pair in a local JSON Lines file. Install MongoDB Server, Database Tools (`mongoimport`), and Shell (`mongosh`). If no server is listening on port 27016, create an empty local database directory and start `mongod --port 27016 --dbpath /path/to/local-bus-db` in a separate terminal. Then import and index the plans:

```bash
mongoimport --uri="mongodb://localhost:27016" --db=bus_least_interchange --collection=plan --file=bus_plans.jsonl
mongosh "mongodb://localhost:27016/bus_least_interchange" --eval 'db.plan.createIndex({from_to: 1})'
```

The `-->` delimiter is exact. Every `routes` entry must refer to routes that serve that leg in the correct direction. [`BusPassengerBatch()`](CoreModule/src/main/java/Utils/SimUtil.java) queries the collection in batches; missing plans cause demand records to be skipped. Enable `log.busDemandAudit=on` and check that missing-plan and failed-task counts are zero before treating a run as complete-demand validation. The current implementation tolerates missing plans and reports them in the audit.

**2. Calculate bus vehicle paths on the road network.** At initialization, `BusFactory.initializeShortestPaths()` snaps route stops to road nodes and runs Dijkstra between consecutive stops. It caches these paths in memory. This vehicle-routing cache is separate from the passenger MongoDB collection and does not populate it. Ensure every consecutive stop pair has a usable road path.

The repository contains the runtime readers and route/network resources, but no standalone generator for the passenger MongoDB collection. The offline preparation above describes the required output contract; it is not an included preprocessing command.

### Metro — station network and precomputed passenger paths

Minimum mode-specific input for the existing Hong Kong launcher is the coherent rail resource bundle below. Reuse the tracked files for Hong Kong. A two-station JSON example describes a format, but is **not** sufficient to run the unmodified train factory: it dispatches a fixed set of Hong Kong lines, and the random passenger generator samples `StationCode` values across the network.

| Config key | Required file and schema |
| --- | --- |
| `file.mtr.networkTopology` | `Graph/Rail/MTR_Service_Network.csv`: `Line Code,Direction,Station Code,Station ID,Chinese Name,English Name,Sequence,Lat,Lng`. Codes must match the Java `LineCode` / `StationCode` enums. |
| `file.mtr.untraveledStations` | `Graph/Rail/mtr_stations_untraveled.json`: `{line: {current_station: {terminal: [remaining_stations]}}}` for platform/direction lookup. |
| `file.mtr.networkRouteplan` | `Graph/Rail/mtr_line_routeplan.json`: `{line: {origin_terminal: {destination_terminal: [remaining_stations]}}}` for train routes. Lists exclude the starting station and include the destination. |
| `file.mtr.adjacentStationETA` | `Graph/Rail/stationcode_distance_googlemap.json`: `{line: [{from, to, duration, distance}]}`. Runtime reads `duration` in seconds and assigns it to both directions. |
| `file.mtr.passengerTravelplan` | `Graph/Rail/mtr_travel_plan_database_least_interchange.json`: precomputed OD plans loaded by `MTRTravelPlanMaker`. |
| `file.mtr.StationExits` | `Graph/Rail/MTR_Station_Exits.csv`: `Name-Exit,longitude,latitude`, e.g. `KET-C,114.128085,22.28133296`. |

**Prepare the metro shortest paths before startup.** Build a station/line graph from the service routes and adjacent-station travel times, with transfer edges at valid interchange stations. For the configured least-interchange variant, minimize line changes and define a consistent secondary cost when generating your own plans. Export all OD pairs the demand generator can select, with the following schema. This existing KET → HKU record illustrates a direct ride:

```json
{
  "KET": {
    "HKU": {
      "stationSequence": ["KET", "HKU"],
      "interchangeSequence": [],
      "lineSequence": ["ISL"],
      "totalDistance": 738,
      "totalTime": 120
    }
  }
}
```

`stationSequence` contains the full station path, `interchangeSequence` only the transfer stations, and `lineSequence` the lines taken in order. The shipped data uses metres and seconds for the totals. Train running times come from the separate adjacent-station ETA file. [`MTRTravelPlanMaker`](CoreModule/src/main/java/RoutingModule/MTRTravelPlanMaker.java) **only loads and looks up** this JSON; it does not compute missing routes at startup. A standalone generator is not included. Recompute the related route/ETA/OD files together when changing the network.

Apply the metro row in the mode table and set a small synthetic demand:

```properties
simulation.multimodal.mtrPassengersPerStep=1
```

The current launcher calls `SimUtil.randomRailTransitPassengerGenerator()` each step; it does **not** read an observed metro passenger input file. To use observed OD/time records, adapt that call to create passengers with `MTRTravelPlanMaker.getTravelPlan(origin, destination)`. Train supply and headways are defined in [`MTRTrainFactory`](CoreModule/src/main/java/EntityModule/Transportation/MTRTrainFactory.java), with no separate train-supply CSV.

The current station-exit reader passes an absolute filesystem path to a classpath resource loader and can log `Railway exit data file cannot be read` even when the CSV exists. The station-to-station synthetic passenger flow does not use exits; applications requiring access/egress need that loader corrected. Retain the file and config entry when preparing the resource bundle.
