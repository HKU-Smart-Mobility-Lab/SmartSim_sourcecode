// src/main/java/GUIModule/controller/SimulationController.java
package GUIModule.controller;

import GUIModule.service.SimulationService;
import GUIModule.service.SimulationStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.context.support.WebApplicationContextUtils;
import org.springframework.web.servlet.View;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.http.HttpServletRequest;
import java.io.File;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

@RestController
public class SimulationController {

    private static final Logger logger = LoggerFactory.getLogger(SimulationController.class);

    private final SimulationService simSvc;
    private final View error;

    @Autowired
    public SimulationController(SimulationService simSvc, View error) {
        this.simSvc = simSvc;
        this.error = error;
    }

    /** 1) set the project directory so core code can load its config.properties */
    @CrossOrigin(origins = "*")
    @PostMapping("/project")
    public ResponseEntity<?> setProject(@RequestBody ProjectRequest req) {
        // 检查指定目录下是否存在 config.properties 文件
        File configFile = new File(req.getProjectDir(), "config.properties");
        if(!configFile.exists()){
            return ResponseEntity.badRequest().body("config.properties does not exist under your project directory");
        }
        simSvc.setProjectDir(req.getProjectDir());
        return ResponseEntity.ok().build();
        // TODO: add bad request if project dir cannot be set
    }

    /** 2) override any subset of your config.properties keys */
    @CrossOrigin(origins = "*")
    @PostMapping("/config")
    public ResponseEntity<?> setConfig(@RequestBody ConfigRequest req) {
        // 检查项目目录是否已设置
        if (simSvc.getProjectDir() == null) {
            return ResponseEntity.badRequest()
                    .body("Project directory is not set. Please set it before overriding configuration.");
        }
        // 检查是否有 simulation 正在运行
        if (simSvc.getStatus() == SimulationStatus.RUNNING) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("Simulation is already running. Cannot override configuration while simulation is running.");
        }

        Map<String, String> params = req.getParams();

        // Require both time parameters
        if (params.containsKey("simulation.tInitial") != params.containsKey("simulation.tEnd")) {
            return ResponseEntity.badRequest()
                    .body("Both simulation.tInitial and simulation.tEnd must be provided together");
        }

        // Time parameter validations if present
        if (params.containsKey("simulation.tInitial")) {
            try {
                double tInitial = Double.parseDouble(params.get("simulation.tInitial"));
                double tEnd = Double.parseDouble(params.get("simulation.tEnd"));

                if (tInitial >= tEnd) {
                    return ResponseEntity.badRequest()
                            .body("Invalid configuration: tInitial (" + tInitial +
                                    ") must be less than tEnd (" + tEnd + ")");
                }

                if (tInitial < 0) {
                    return ResponseEntity.badRequest()
                            .body("Invalid configuration: tInitial (" + tInitial +
                                    ") cannot be negative");
                }
            } catch (NumberFormatException e) {
                return ResponseEntity.badRequest()
                        .body("Invalid time values: simulation.tInitial and simulation.tEnd must be numeric");
            }
        }

        // Sample percentage validations
        String[] samplePercentParams = {
                "simulation.taxiDriverSamplePercentage",
                "simulation.taxiOrderSamplePercentage",
                "simulation.privateCarsSamplePercentage"
        };

        for (String param : samplePercentParams) {
            if (params.containsKey(param)) {
                try {
                    double percentage = Double.parseDouble(params.get(param));

                    if (percentage < 0) {
                        return ResponseEntity.badRequest()
                                .body("Invalid configuration: " + param + " (" + percentage +
                                        ") cannot be negative");
                    }

                    // Add specific validations for taxi percentages
                    if ((param.equals("simulation.taxiDriverSamplePercentage") ||
                            param.equals("simulation.taxiOrderSamplePercentage")) &&
                            percentage > 100) {
                        return ResponseEntity.badRequest()
                                .body("Invalid configuration: " + param + " (" + percentage +
                                        ") cannot exceed 100%");
                    }
                } catch (NumberFormatException e) {
                    return ResponseEntity.badRequest()
                            .body("Invalid value: " + param + " must be numeric");
                }
            }
        }

        // Multimodal transit validation
        if (params.containsKey("simulation.multimodal.transit")) {
            String transitValue = params.get("simulation.multimodal.transit").toLowerCase();
            if (!transitValue.equals("on") && !transitValue.equals("off")) {
                return ResponseEntity.badRequest()
                        .body("Invalid configuration: simulation.multimodal.transit must be 'on' or 'off'");
            }
        }
        simSvc.setOverrideConfig(req.getParams());
        return ResponseEntity.ok().build();
    }

    /** 3) start one simulation run */
    @CrossOrigin(origins = "*")
    @PostMapping("/simulation/start")
    public ResponseEntity<?> start() {
        if (simSvc.getStatus() == SimulationStatus.RUNNING) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body("Simulation is already running. " +
                            "Please stop the current simulation before starting a new one.");
        }
        if (simSvc.getProjectDir() == null) {
            return ResponseEntity.badRequest()
                    .body("Project directory is not set. Please set it before starting the simulation.");
        }
        simSvc.startSimulation();
        return ResponseEntity.ok().build();
    }

    /** 4) stop it early if desired */
    @CrossOrigin(origins = "*")
    @PostMapping("/simulation/stop")
    public ResponseEntity<?> stop() {
        simSvc.stopSimulation();
        return ResponseEntity.ok().build();
    }

    /** 5) poll status & progress */
    @CrossOrigin(origins = "*")
    @GetMapping("/simulation/status")
    public StatusResponse status() {
        return new StatusResponse(
                simSvc.getStatus(),
                simSvc.getProgress(),
                simSvc.getErrorMessage()
        );
    }

    @CrossOrigin(origins = "*")
    @PostMapping("/shutdown")
    public ResponseEntity<String> shutdown(HttpServletRequest request) {
        logger.info("Application shutdown requested via API");

        // Use CompletableFuture for better thread management
        CompletableFuture.runAsync(() -> {
            try {
                // Small delay to allow response to be sent
                logger.info("Preparing for shutdown in 500ms...");
                Thread.sleep(500);

                logger.info("Executing JVM shutdown");

                // Execute a clean shutdown by directly exiting the JVM
                // This is the most reliable approach when the servlet context is not available
                System.exit(0);

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                logger.warn("Shutdown thread interrupted, still proceeding with exit");
                System.exit(0);
            } catch (Exception e) {
                logger.error("Error during shutdown: {}", e.getMessage());
                // Still exit with success code - the shutdown was intentional
                System.exit(0);
            }
        });


        return ResponseEntity.ok("Application shutdown initiated");
    }

    // --- request/response DTOs ---

    public static class ProjectRequest {
        private String projectDir;
        public String getProjectDir()   { return projectDir; }
        public void setProjectDir(String d) { this.projectDir = d; }
    }

    public static class ConfigRequest {
        private Map<String,String> params;
        public Map<String,String> getParams()      { return params; }
        public void setParams(Map<String,String> m){ this.params = m; }
    }

    public static class StatusResponse {
        private SimulationStatus status;
        private int progress;
        private String errorMessage;
        public StatusResponse(SimulationStatus s, int p, String e) {
            this.status = s; this.progress = p; this.errorMessage = e;
        }
        public SimulationStatus getStatus()  { return status; }
        public int             getProgress(){ return progress; }
        public String          getErrorMessage(){ return errorMessage; }
    }
}
