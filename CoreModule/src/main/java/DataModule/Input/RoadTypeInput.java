package DataModule.Input;


import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultDirectedGraph;
import org.jgrapht.graph.DefaultEdge;
import org.jgrapht.nio.ImportException;
import org.jgrapht.nio.graphml.GraphMLImporter;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * The type Road type input.
 *
 * @author ZhangYuhao
 * @version 1.0
 * @date 2023 /4/22 17:17
 */
public class RoadTypeInput {
    public Graph<Integer, DefaultEdge> loadGraphFromFile(String filePath) {
        // Create a new directed graph with integer vertices and default edges
        Graph<Integer, DefaultEdge> graph = new DefaultDirectedGraph<>(DefaultEdge.class);
        GraphMLImporter<Integer, DefaultEdge> importer = new GraphMLImporter<>();

        try (InputStream inputStream = new FileInputStream(filePath)) {
            importer.importGraph(graph, inputStream);
        } catch (IOException | ImportException e) {
            e.printStackTrace();
        }

        return graph;
    }
}
