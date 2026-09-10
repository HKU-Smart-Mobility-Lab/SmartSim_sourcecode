package DataModule.Statistics;

import EntityModule.Facilities.LineCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.Map;

@Setter
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class BusStatistics {
    private Map<String, Integer> networkPersonTimeMap;
}
