package GUIModule;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class GUIModuleApplication {

    private static final Logger logger = LoggerFactory.getLogger(GUIModuleApplication.class);

    public static void main(String[] args) {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            logger.info("JVM shutdown hook triggered - performing final cleanup");
            // Additional cleanup if needed beyond Spring's context shutdown
        }));

        SpringApplication.run(GUIModuleApplication.class, args);
    }
}