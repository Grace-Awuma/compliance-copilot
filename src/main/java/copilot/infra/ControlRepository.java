package copilot.infra;

import copilot.Control;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import io.qdrant.client.grpc.Collections.Distance;
import io.qdrant.client.grpc.Collections.VectorParams;
import io.qdrant.client.grpc.JsonWithInt.Value;
import io.qdrant.client.grpc.Points.PointStruct;
import io.qdrant.client.grpc.Points.ScoredPoint;
import io.qdrant.client.grpc.Points.SearchPoints;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Future;

import static io.qdrant.client.PointIdFactory.id;
import static io.qdrant.client.ValueFactory.value;
import static io.qdrant.client.VectorsFactory.vectors;
import static io.qdrant.client.WithPayloadSelectorFactory.enable;

/**
 * Plain helper class (NOT an actor) that stores and searches controls in Qdrant.
 * Like OpenAiService, its calls are slow, so actors run them on a separate
 * thread pool and use pipeToSelf.
 */
public class ControlRepository {

    public static final String COLLECTION = "nist_controls";

    private final QdrantClient client;

    public ControlRepository() {
        // gRPC port 6334 on the Docker container, no TLS.
        // The last argument (checkCompatibility = false) skips the client/server
        // version check: client 1.15 works with server 1.20 for everything we use.
        this.client = new QdrantClient(
                QdrantGrpcClient.newBuilder("localhost", 6334, false, false).build());
    }

    /** Creates the collection if it doesn't exist yet. Safe to call every time the app starts. */
    public void init() {
        boolean exists = await(client.collectionExistsAsync(COLLECTION));
        if (!exists) {
            await(client.createCollectionAsync(COLLECTION,
                    VectorParams.newBuilder()
                            .setDistance(Distance.Cosine)
                            .setSize(OpenAiService.EMBEDDING_SIZE)
                            .build()));
        }
    }

    /**
     * Saves (or overwrites) one control. The point ID is a UUID made from the
     * control ID, so "AC-2" always maps to the same point and re-running
     * ingestion never creates duplicates.
     */
    public void save(String controlId, String name, String content, List<Float> vector) {
        UUID pointId = UUID.nameUUIDFromBytes(controlId.getBytes(StandardCharsets.UTF_8));

        PointStruct point = PointStruct.newBuilder()
                .setId(id(pointId))
                .setVectors(vectors(vector))
                .putAllPayload(Map.of(
                        "control_id", value(controlId),
                        "name", value(name),
                        "framework", value("NIST"),
                        "content", value(content)))
                .build();

        await(client.upsertAsync(COLLECTION, List.of(point)));
    }

    /** Returns the k controls whose vectors are closest to the question's vector. */
    public List<Control> search(List<Float> questionVector, int k) {
        List<ScoredPoint> hits = await(client.searchAsync(SearchPoints.newBuilder()
                .setCollectionName(COLLECTION)
                .addAllVector(questionVector)
                .setLimit(k)
                .setWithPayload(enable(true))
                .build()));

        List<Control> controls = new ArrayList<>();
        for (ScoredPoint hit : hits) {
            Map<String, Value> p = hit.getPayloadMap();
            controls.add(new Control(
                    p.get("control_id").getStringValue(),
                    p.get("name").getStringValue(),
                    p.get("content").getStringValue(),
                    hit.getScore()));
        }
        return controls;
    }

    /** How many controls are stored. */
    public long count() {
        return await(client.countAsync(COLLECTION));
    }

    /** Waits for a Qdrant future and turns its checked exceptions into a RuntimeException. */
    private static <T> T await(Future<T> future) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted while waiting for Qdrant", e);
        } catch (Exception e) {
            throw new RuntimeException("Qdrant call failed: " + e.getMessage(), e);
        }
    }
}
