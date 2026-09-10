package EntityModule;

import java.io.IOException;
import java.util.Enumeration;
import java.util.Properties;

/**
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023/8/14 22:33
 */
public class Config {

    private int timeInterval;

    public void init() throws IOException {
        Properties props = new Properties();
        Enumeration<?> en = props.propertyNames();
        while (en.hasMoreElements()) {
            String key = (String) en.nextElement();
            String value = props.getProperty(key);
            System.out.println(key + " : " + value);
        }

    }
}
