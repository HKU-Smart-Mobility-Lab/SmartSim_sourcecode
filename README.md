## Taxi simulator readme

### Data Format

#### Vehicle data format

![img.png](img.png)
   
#### Order data format
```java
{
 "3": [ // start time
  [
   1, // order id
   9244616004, // origin network id
   22.2828113, // origin lat
   114.1504717, // origin lng
   288167546, // dest network id
   22.2844875, // dest lat
   114.1567157, // dest lng
   0, // trip distance, default = 0
   3 // start time
  ]
 ],
 "7": [
  [
   2,
   6563915337,
   22.282867,
   114.1398372,
   2496630039,
   22.2815233,
   114.1627028,
   0,
   7
  ]
 ],
}
```
   
### Vehicle

#### Vehicle status
```java
 /**
* delivery
  */
  DELIVERY(0),

/**
* pick up
  */
  PICKUP(1),

/**
* cruising
  */
  CRUISING(2),

/**
* empty
  */
  EMPTY(3),

/**
* offline
  */
  OFFLINE(4),

/**
* parking
  */
  PARKING(5),

/**
* charging
  */
  CHARGING(6);
```
   Currently, we only use delivery, pickup, cruising and empty status.
  Vehicle properties
```java
 /**
* vehicle status
  */
  private VehicleStatus vehicleStatus;

/**
* distance to next node
  */
  private double distanceToNextNode = 0.0;

/**
* time to next node
  */
  private double timeToNextNode = 0.0;

/**
* time to next nodes
  */
  private List<Double> timeToNextNodes = new ArrayList<>();

/**
* all nodes distance
  */
  private List<Double> distanceList = new ArrayList<>();

/**
* status list
  */
  private List<VehicleStatus> statusList = new ArrayList<>();

/**
* each network node, passenger ids in vehicle
  */
  private List<Long> passengerIdList = new ArrayList<>();

/**
* next node index
  */
  private int nextNodeIndex = 1;

/**
* vehicle start working time
  */
  private int startTime = 0;

/**
* vehicle end working time
  */
  private int endTime = 0;

/**
* vehicle remaining delivery time
  */
  private double remainingTime = 0;

/**
* vehicle current network node info
  */
  private Node currentNode;
```

### Cruising module
  All empty status vehicles will be put into the cruising list. The current cruising method is nearby, we split the area into 4*4 grids, if nearby grids have no cruising target node, we will randomly choose one grid which has network node.
  > Cruising failed scenes
  > 
  > - Network can't calculate cruising path

### Travel plan module
  All passengers have lots of different travel plans which can meet their travel demand. Currently, all passengers' travel plan is taxi, however we can adjust it flexibly.
  > Different methods choosing travel plan
>- Minimum cost 
>- Minimum time 

### Matching module
#### Hungarian algorithm
  For Hungarian algorithm, our input is unfinished order and cruising vehicle. We will calculate approximate distance between each vehicle and order as their pick up distance and weight. The Hungarian algorithm will calculate the overall minimum cost by weight. Then we can achieve the matching pairs.
  >Different weights used for Hungarian algorithm
>- Minimum overall pickup distance

#### Matching radius algorithm
  For matching radius algorithm, we defined the minimum distance a, which means the distance between driver and passenger is less than a. We will put this pair of driver and passenger in a matching queue.

#### Grid area matching algorithm
  For this part, we split the Hong Kong area into 400*400 grids. Once the grid of driver and passenger meet the condition that they are nearby, we will put this pair of driver and passenger in a matching queue. 
  
#### Shortest path module
  After matching process, we will calculate pickup path between vehicle and passenger and delivery path depending on passengers' travel demand.
  >Different shortest path algorithm
>- Dijkstra algorithm
>- AStar algorithm

  >Different cost function
>- Least distance✅
>- Least time cost✅
  
We will calculate each link segment distance in this part for the car status update.
#### Status update module
  This part mainly updates vehicles' status, next node index and passengers' status. We also introduce more orders by their start time in this part. 
  
#### Speed update module
  Common speed update formula
  ![img_1.png](img_1.png)
  Simulator speed update formula
```java
public static double speedCal(double carLength, int carNum, double linkLength, double freeSpeed) {
    return Math.max(freeSpeed*(1-carNum/linkLength*carLength), 1);
}
```
  Since our simulator is a multimodal simulator, buses will also affect the speed of vehicles in links. So we  conducted research on the length of public transportation and taxis in Hong Kong and found that the length of public transportation is approximately twice that of taxis. Therefore, when calculating the speed of vehicles on the road, we also considered these two types of vehicles. If there are more types of vehicles accelerating in the future, the speed update module can be adapted. At the same time, in order to avoid the number of vehicles on the road reaching the formula threshold, which means the speed becomes 0, we have set a minimum speed of 1km/h to ensure that the simulator can operate normally.