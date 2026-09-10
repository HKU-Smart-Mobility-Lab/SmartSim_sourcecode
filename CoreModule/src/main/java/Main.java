import EntityModule.Demand.Passenger;
import EntityModule.Transportation.Car;
import MainFunction.Simulator;
import PricingModule.PricingService;
import RoutingModule.MatchingValue;
import RoutingModule.TravelPlan;
import ServiceModule.Service;
import Utils.TaxiModuleTimeEnum;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.temporal.ChronoUnit;


import java.io.*;
import java.time.LocalTime;
import java.util.*;
import java.util.stream.Stream;
import com.google.gson.Gson;
import org.apache.logging.log4j.*;


import static java.time.LocalTime.now;


/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/8/14 22:29
 */

public class Main {
    private static final Logger logger = LogManager.getLogger(Main.class);

    /**
     * main
     *
     * @throws IOException ioexception
     */
    public void entry() throws IOException, InterruptedException {

        Service service = new Service();
        // 1. 数据输入（出行需求，还有初始的车辆位置，Infrastructure的数据）
        // 1.1 读取配置文件
        String root = System.getProperty("user.dir");
        String FileName = "config.properties";
        String filePath = root + File.separator +"CoreModule"+ File.separator + "src" + File.separator + "main"
            + File.separator + "resources" + File.separator + FileName;
        BufferedReader bufferedReader = new BufferedReader(new FileReader(filePath));
        Properties props = new Properties();
        props.load(bufferedReader);

        // 2. 运行仿真器
        Simulator simulator = new Simulator(props, new PricingService(props));
        simulator.reset();
        Map<String, String> actions;
        Map<Integer, MatchingValue> matchRes = new HashMap<>();
        int res = 0;
        boolean isPrintSimInfo = false;


        // 进度条
        char incomplete = '░'; // U+2591 Unicode Character 表示还没有完成的部分
        char complete = '█'; // U+2588 Unicode Character 表示已经完成的部分
        StringBuilder stringBuilder = new StringBuilder();
        Stream.generate(() -> incomplete).limit(100).forEach(stringBuilder::append);
        int percentBar = 0;
        int totalSteps = simulator.getTotalSteps();
        Gson gson = new Gson();

        List<Integer> hourMatch = new ArrayList<>();
        int lastHourMatch = 0;
        LocalTime startTime = now();
        System.out.println("开始仿真：" + startTime);
        LocalTime tmepTime;
        double spendTime;

        ChronoUnit timeFormat = ChronoUnit.MILLIS;
        TaxiModuleTimeEnum cruisingModule = TaxiModuleTimeEnum.CRUISING_MODULE;
        TaxiModuleTimeEnum matchingModule = TaxiModuleTimeEnum.MATCHING_MODULE;
        TaxiModuleTimeEnum shortestPathModule = TaxiModuleTimeEnum.SHORTEST_PATH_MODULE;
        TaxiModuleTimeEnum statusUpdateModule = TaxiModuleTimeEnum.STATUS_UPDATE_MODULE;
        TaxiModuleTimeEnum speedUpdateModule = TaxiModuleTimeEnum.SPEED_UPDATE_MODULE;
        for (int i = 0; i < totalSteps; i++) {
            if (percentBar != (i + 1) * 100 / totalSteps) {
                stringBuilder.replace(percentBar, (i + 1) * 100 / totalSteps, String.valueOf(complete));
                String processBar = "\r" + stringBuilder;
                String percent = " " + (i + 1) * 100 / totalSteps + "%";
                System.out.print(processBar + percent);
                percentBar = (i + 1) * 100 / totalSteps;
            }

            tmepTime = now();
            // 司机巡游
            simulator.cruisingStep();
            spendTime = timeFormat.between(tmepTime, now());
            cruisingModule.setTime(cruisingModule.getTime() + spendTime);

            // 仿真步骤
            tmepTime = now();
//            simulator.routingStep(simulator.getLeftPassengers());
            if (isPrintSimInfo){
                System.out.println("剩余乘客出行计划更新：" + now());
            }

            // 未匹配订单的travel plan
            Map<Integer, List<TravelPlan>> travelPlan = simulator.achieveNoMatchedPassengersTravelPlan();
            Map<Integer, TravelPlan> priceActions = service.getPricingActions(travelPlan);
            if (isPrintSimInfo){
                System.out.println("获取乘客出行计划：" + now());
            }
            // 未匹配订单的 id：订单
            Map<Integer, Passenger> passengerMap = simulator.achieveNoMatchedPassengers();

            // 未匹配的司机 id: 司机
            List<Car> carList = simulator.achieveCruisingCar();
            if (isPrintSimInfo){
                System.out.println("待匹配乘客和司机数量分别为：" + passengerMap.size() + "\t" + carList.size());
            }
            // FIXME: if main.java is not deprecated, substitute the hardcoded matching radius with config property
            matchRes = service.getMatchingActions(priceActions, passengerMap, carList, 5000);
            if (isPrintSimInfo){
                System.out.println("获取乘客和司机匹配对：" + now());
                System.out.println(gson.toJson(matchRes));
            }
            spendTime = timeFormat.between(tmepTime, now());
            matchingModule.setTime(matchingModule.getTime() + spendTime);
            tmepTime = now();
            simulator.passengerRouteUpdate(matchRes);
            spendTime = timeFormat.between(tmepTime, now());
            shortestPathModule.setTime(shortestPathModule.getTime() + spendTime);

            if (isPrintSimInfo){
                System.out.println("更新匹配上的司机信息：" + now());
            }
            res = res + matchRes.size();
            if ((i+1) % 720 == 0) {
                hourMatch.add(res-lastHourMatch);
                lastHourMatch = res;
            }

            // 状态更新
            tmepTime = now();
            simulator.statusUpdate(matchRes, null);
            spendTime = timeFormat.between(tmepTime, now());
            statusUpdateModule.setTime(statusUpdateModule.getTime() + spendTime);

            if (isPrintSimInfo){
                System.out.println("已匹配司机订单状态更新：" + now());
            }

            // 车速更新
            if ((i+1) % 360 == 0) {
                tmepTime = now();
                simulator.speedUpdate();
                spendTime = timeFormat.between(tmepTime, now());
                speedUpdateModule.setTime(speedUpdateModule.getTime() + spendTime);
            }
            if (isPrintSimInfo){
                System.out.println("车速更新：" + now());
            }

            // 时间更新
            simulator.setCurrentTime(simulator.getCurrentTime() + 5);
        }

        System.out.println("结束仿真: " + now());
        System.out.println("simulating total time: " + timeFormat.between(startTime, now())/1000);

//        SimUtil.writeVehicleInfoToCsv();


        double totalOrderNum = 0.0;
        for (List<Passenger> passengers: simulator.taxiPassengers.values()) {
            totalOrderNum += passengers.size();
        }
        System.out.println(res / totalOrderNum);
        System.out.println(hourMatch);
        System.out.println("cruising module spend time: " + cruisingModule.getTime()/1000);
        System.out.println("matching module spend time: " + matchingModule.getTime()/1000);
        System.out.println("shortest path module spend time: " + shortestPathModule.getTime()/1000);
        System.out.println("status update module spend time: " + statusUpdateModule.getTime()/1000);
        System.out.println("speed update module spend time: " + speedUpdateModule.getTime()/1000);

        String carInfoPath = root + File.separator + "CoreModule" + File.separator + "src" + File.separator + "main"
                + File.separator + "resources" + File.separator + "car.json";
        String matchResPath = root + File.separator + "CoreModule" + File.separator + "src" + File.separator + "main"
                + File.separator + "resources" + File.separator + "matchRes.json";
        String orderInfo = root + File.separator + "CoreModule" + File.separator + "src" + File.separator + "main"
                + File.separator + "resources" + File.separator + "orderInfo.json";
        ObjectMapper mapper = new ObjectMapper();
        Map<Integer, Map<String, Object>> carInfoMap = new HashMap<>();
        simulator.vehicles.forEach(vehicle -> {
            Map<String, Object> carInfo = new HashMap<>();
            carInfo.put("distance_list", vehicle.getDistanceList());
            carInfo.put("status_list", vehicle.getStatusList());
            carInfo.put("passenger_list", vehicle.getPassengerIdList());
            List<List<Double>> pos = new ArrayList<>();
            vehicle.getItineraryNodeIdList().forEach(p -> {
                pos.add(Arrays.asList(p.getCoord().getX(), p.getCoord().getY()));
            });
            carInfo.put("pos_list", pos);
            carInfoMap.put(vehicle.getId(), carInfo);
            if ((vehicle.getDistanceList().size() != pos.size()-1) && (vehicle.getDistanceList().size()!=0)){
                System.out.println("time_pos");
                System.out.println(vehicle.getDistanceList().size());
                System.out.println(pos.size());
                System.out.println("------");
            }
            if ((vehicle.getDistanceList().size() != vehicle.getStatusList().size() -1) && (vehicle.getDistanceList().size()!=0)){
                System.out.println("time_status");
                System.out.println(vehicle.getDistanceList().size());
                System.out.println(vehicle.getStatusList().size());
                System.out.println(vehicle.getStatusList());
                System.out.println("------");
            }
            if ((vehicle.getDistanceList().size() != vehicle.getPassengerIdList().size() -1) && (vehicle.getDistanceList().size()!=0)){
                System.out.println("time_passengerId");
                System.out.println(vehicle.getDistanceList().size());
                System.out.println(vehicle.getPassengerIdList().size());
                System.out.println("------");
            }
        });

        try {
            mapper.writeValue(new File(carInfoPath), carInfoMap);
            mapper.writeValue(new File(matchResPath), simulator.getRecordMatchRes());
            mapper.writeValue(new File(orderInfo), simulator.getAllPassengerPos());

        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        Main main = new Main();
        main.entry();
    }
}
