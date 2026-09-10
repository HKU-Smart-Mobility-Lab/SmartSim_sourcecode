// src/main/java/GUIModule/service/SimulationService.java
package GUIModule.service;

import MainFunction.SmartSimLauncher;
import GUIModule.service.SimulationStatus;
import Utils.SimUtil;
import lombok.Getter;
import lombok.Setter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import javax.annotation.PreDestroy;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.*;

@Service
@Getter
@Setter
public class SimulationService {

    private static final Logger logger = LoggerFactory.getLogger(SimulationService.class);

    // 移除 Thread simThread;
    // 新增 ExecutorService 与 Future 用于管理 simulation 任务
    private ExecutorService simulationExecutor = Executors.newSingleThreadExecutor();
    private Future<?> simulationFuture;

    private volatile SimulationStatus status = SimulationStatus.NOT_STARTED;
    private volatile String errorMessage = null;

    private String projectDir;
    private Properties overrideProps = new Properties();
    private SmartSimLauncher launcher;

    // 新增，用于强制终止 simulation 线程
    private volatile Thread simulationThread;

    /**
     * Front‑end calls to set the project root so SmartSimLauncher.loadConfig()
     * finds your config.properties.
     */
    public void setProjectDir(String projectDir) {
        this.projectDir = projectDir;
        logger.info("Project directory set to: {}", projectDir);
    }

    /**
     * Front‑end can supply any subset of keys found in config.properties.
     */
    public void setOverrideConfig(Map<String, String> params) {
        overrideProps.putAll(params);
        logger.info("Override configuration set: {}", params);
    }

    /**
     * Start exactly one simulation run.
     */
    public synchronized void startSimulation() {
        if (status == SimulationStatus.RUNNING) {
            logger.warn("Attempt to start simulation when already running");
            throw new IllegalStateException("Simulation already running");
        }
        status = SimulationStatus.RUNNING;
        errorMessage = null;
        logger.info("Starting simulation...");

        try{
            simulationFuture = simulationExecutor.submit(() -> {
                // 记录当前线程引用
                simulationThread = Thread.currentThread();
                try {
                    // 1) Set working directory based on projectDir
                    if (projectDir != null) {
                        System.setProperty("user.dir", projectDir);
                        logger.info("Working directory set to: {}", projectDir);
                    }

                    // 2) Create one launcher instance
                    launcher = new SmartSimLauncher(projectDir);

                    // 3) Load configuration and apply overrides
                    Properties props = launcher.loadConfig();
                    overrideProps.forEach((k, v) -> props.setProperty(String.valueOf(k), String.valueOf(v)));
                    logger.info("Configuration loaded and overrides applied: {}", props);

                    // 4) Inject the merged configuration into the launcher instance.
                    //    (This requires adding a setter in SmartSimLauncher.)
                    launcher.setConfigProperties(props);
                    logger.info("Merged configuration injected into launcher instance.");

                    // 5) Initialize the simulation components
                    launcher.initialize();
                    logger.info("Simulation initialized.");

                    // 6) Run simulation (blocking call)
                    logger.info("Simulation started; entering simulation loop...");
                    launcher.simulate();

                    logger.info("Simulation loop finished, cleaning up...");
                    launcher.cleanUp();
                    System.gc();

                    status = SimulationStatus.COMPLETED;
                    logger.info("Simulation completed successfully.");
                } catch (InterruptedException e) {
                    if(launcher != null) {
                        launcher.cleanUp();
                    }
                    errorMessage = e.toString();
                    logger.error("Simulation has been interrupted: ", e);
                } catch (Exception e) {
                    status = SimulationStatus.ERROR;
                    if(launcher != null) {
                        launcher.cleanUp();
                    }
                    errorMessage = e.toString();
                    logger.error("Simulation error: ", e);

                } finally {
                    if(launcher != null) {
                        launcher.cleanUp();
                    }
                    // 清理引用以便 GC 回收
                    launcher = null;
                    simulationFuture = null;
                    simulationThread = null;
                }
            });
        } catch (RejectedExecutionException e) {
            // Handle the case where executor might reject our task
            status = SimulationStatus.ERROR;
            errorMessage = "Failed to start simulation: " + e.getMessage();
            logger.error("Failed to start simulation due to executor rejection", e);

            // Try to reset executor for next attempt
            forceExecutorReset();
        }

    }

    /**
     * Immediately stops the running simulation and ensures all resources are properly released.
     * This method handles both our executor service and any thread pools that might exist
     * within the simulation components.
     */
    public synchronized void stopSimulation() {
        if (status == SimulationStatus.RUNNING) {
            logger.info("Attempting to stop simulation immediately...");

            // First mark status as stopped to signal any internal components
            status = SimulationStatus.STOPPED;

            // Cancel and interrupt our main simulation future
            if (simulationFuture != null && !simulationFuture.isDone()) {
                simulationFuture.cancel(true);

                if (simulationThread != null) {
                    simulationThread.interrupt();

                    // Give a very short grace period for thread to notice interruption
                    try {
                        simulationFuture.get(300, TimeUnit.MILLISECONDS);
                        logger.info("Simulation stopped via interruption");
                    } catch (TimeoutException e) {
                        logger.warn("Simulation thread did not respond to interruption, using forceful termination");
                        try {
                            simulationThread.stop(); // Drastic but needed for immediate termination
                            logger.info("Simulation thread forcibly terminated");
                        } catch (Exception ex) {
                            logger.error("Error while forcibly terminating thread: {}", ex.getMessage());
                        }
                    } catch (Exception e) {
                        // Other exceptions during cancellation - can be ignored
                        logger.debug("Exception during cancellation: {}", e.getMessage());
                    }
                }
            }

            // Force cleanup of simulation components and internal thread pools
            if (launcher != null) {
                try {
                    // First invoke launcher's own cleanup
                    launcher.cleanUpThreadPools();

                    // Additionally call explicit shutdown on components that might have thread pools
                    if (launcher.getSimulator() != null) {
                        launcher.getSimulator().shutdownSimulatorThreadPools();
                    }

                    // Force cleanup of SimUtil thread pools
//                    SimUtil.shutdownMongoRelatives();

                    // Explicitly null any remaining fields that might hold references
                    // to prevent memory leaks
                    launcher = null;
                } catch (Exception e) {
                    logger.warn("Error during cleanup of simulation components: {}", e.getMessage());
                }
            }

            // Reset our internal state
            simulationFuture = null;
            simulationThread = null;

            // Force complete shutdown and recreation of our executor service
            forceExecutorReset();

            // Request garbage collection to clean up any remaining resources
            System.gc();

            logger.info("Simulation stopped completely and all resources reset");
        } else {
            logger.info("No active simulation to stop");
            // Still ensure executor is fresh
            forceExecutorReset();
        }
    }

    /**
     * Shuts down the current executor service and creates a new one.
     * This ensures we have a fresh executor for the next simulation run.
     */
    private void shutdownAndRecreateExecutor() {
        try {
            if (simulationExecutor != null && !simulationExecutor.isShutdown()) {
                simulationExecutor.shutdownNow();

                // Wait up to 2 seconds for existing tasks to terminate
                try {
                    if (!simulationExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                        logger.warn("Executor did not terminate in the allotted time");
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    logger.warn("Interrupted while waiting for executor shutdown");
                }
            }
        } catch (Exception e) {
            logger.error("Error shutting down executor: {}", e.getMessage());
        } finally {
            // Create a new executor regardless of shutdown success
            // Note: We need to modify the field definition to remove final
            simulationExecutor = Executors.newSingleThreadExecutor();
        }
    }

    /**
     * Force complete shutdown of the executor service and recreate it.
     * This handles the case where internal tasks might be maintaining references
     * to terminated thread pools.
     */
    private void forceExecutorReset() {
        try {
            if (simulationExecutor != null) {
                // Force immediate shutdown with aggressive approach
                simulationExecutor.shutdownNow();

                try {
                    // Wait briefly for termination
                    if (!simulationExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                        logger.warn("Executor did not terminate in the allotted time");
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }

                // Explicitly null the reference before recreating
                simulationExecutor = null;
            }
        } catch (Exception e) {
            logger.error("Error during executor force reset: {}", e.getMessage());
        } finally {
            // Create a fresh executor from scratch
            simulationExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = Executors.defaultThreadFactory().newThread(r);
                t.setDaemon(true); // Make threads daemon to ensure they don't prevent app shutdown
                return t;
            });
        }
    }

    public SimulationStatus getStatus() {
        return status;
    }

    public int getProgress() {
        if (launcher != null && status == SimulationStatus.RUNNING) {
            return launcher.getCurrentSimulationProgress();
        }
        // For a completed simulation, we return 100; for all other states, return 0
        if (status == SimulationStatus.COMPLETED) {
            return 100;
        }
        return 0;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    /**
     * Clean up resources when the service is being destroyed or the application is shutting down.
     * This ensures no executor threads are left running.
     */
    @PreDestroy
    public void destroy() {
        logger.info("Application shutting down - performing final cleanup");

        try {
            // First, stop any running simulation
            stopSimulation();

            // Ensure launcher is fully cleaned up
            if (launcher != null) {
                try {
                    launcher.cleanUp();

                    // If you have specific thread pool cleanup in launcher
                    launcher.cleanUpThreadPools();

                    // If simulator is accessible and has its own thread pools
                    if (launcher.getSimulator() != null) {
                        launcher.getSimulator().shutdownSimulatorThreadPools();
                    }
                } catch (Exception e) {
                    logger.warn("Error cleaning up launcher resources during shutdown: {}", e.getMessage());
                } finally {
                    launcher = null;
                }
            }

            // Final executor service shutdown
            if (simulationExecutor != null) {
                try {
                    // Force immediate shutdown
                    simulationExecutor.shutdownNow();

                    // Brief wait for termination
                    if (!simulationExecutor.awaitTermination(3, TimeUnit.SECONDS)) {
                        logger.warn("Executor service did not terminate completely during application shutdown");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    logger.warn("Interrupted while waiting for executor shutdown");
                } catch (Exception e) {
                    logger.error("Error during final executor shutdown: {}", e.getMessage());
                } finally {
                    simulationExecutor = null;
                }
            }

            // Reset all state
            simulationFuture = null;
            simulationThread = null;
            status = SimulationStatus.STOPPED;

            // Request garbage collection
            System.gc();

            logger.info("Application shutdown cleanup complete");
        } catch (Exception e) {
            logger.error("Unexpected error during application shutdown: {}", e.getMessage(), e);
        }
    }
}