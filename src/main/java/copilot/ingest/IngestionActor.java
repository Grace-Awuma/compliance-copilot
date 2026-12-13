package copilot.ingest;

import akka.actor.typed.ActorRef;
import akka.actor.typed.Behavior;
import akka.actor.typed.javadsl.AbstractBehavior;
import akka.actor.typed.javadsl.ActorContext;
import akka.actor.typed.javadsl.Behaviors;
import akka.actor.typed.javadsl.Receive;
import com.opencsv.CSVReader;
import copilot.CborSerializable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads the NIST CSV and sends every usable base control to the EmbeddingActor.
 *
 * It keeps at most MAX_IN_FLIGHT controls "in flight" at once (backpressure),
 * so OpenAI isn't flooded with 299 requests at the same moment. Each reply
 * frees a slot and the next control is sent.
 *
 * Re-running ingestion is safe: each control always maps to the same Qdrant
 * point, so points are overwritten, never duplicated.
 */
public class IngestionActor extends AbstractBehavior<IngestionActor.Command> {

    // ---------- Messages ----------

    public interface Command extends CborSerializable {}

    /** Start loading the CSV at this path (relative to the project folder). */
    public record StartIngestion(String csvPath) implements Command {}

    /** Internal: an EmbeddingActor reply, translated into this actor's own type (message adapter). */
    private record WrappedEmbedded(EmbeddingActor.Embedded result) implements Command {}

    private static final int MAX_IN_FLIGHT = 20;

    /** One control to embed. Not a message, just data. */
    private record ControlRow(String id, String name, String content) {}

    // ---------- State ----------

    private final ActorRef<EmbeddingActor.Command> embedder;
    private final ActorRef<EmbeddingActor.Embedded> embeddedAdapter;

    private final Deque<ControlRow> pending = new ArrayDeque<>();
    private int inFlight = 0;
    private int succeeded = 0;
    private int failed = 0;
    private int total = 0;
    private long startedAtMillis = 0;

    // ---------- Setup ----------

    public static Behavior<Command> create(ActorRef<EmbeddingActor.Command> embedder) {
        return Behaviors.setup(context -> new IngestionActor(context, embedder));
    }

    private IngestionActor(ActorContext<Command> context, ActorRef<EmbeddingActor.Command> embedder) {
        super(context);
        this.embedder = embedder;
        // Adapted response: the embedder replies with Embedded, we receive it as WrappedEmbedded
        this.embeddedAdapter = context.messageAdapter(EmbeddingActor.Embedded.class, WrappedEmbedded::new);
    }

    // ---------- Message handling ----------

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(StartIngestion.class, this::onStart)
                .onMessage(WrappedEmbedded.class, this::onEmbedded)
                .build();
    }

    private Behavior<Command> onStart(StartIngestion msg) {
        if (inFlight > 0 || !pending.isEmpty()) {
            getContext().getLog().warn("Ingestion is already running; ignoring the new request.");
            return this;
        }

        List<ControlRow> rows;
        try {
            rows = loadControls(msg.csvPath());
        } catch (Exception e) {
            getContext().getLog().error("Could not read {}: {}", msg.csvPath(), e.getMessage());
            return this;
        }

        pending.addAll(rows);
        total = rows.size();
        succeeded = 0;
        failed = 0;
        startedAtMillis = System.currentTimeMillis();
        getContext().getLog().info("Ingestion started: {} controls to embed.", total);

        sendMore();
        return this;
    }

    private Behavior<Command> onEmbedded(WrappedEmbedded wrapped) {
        inFlight--;
        if (wrapped.result().success()) {
            succeeded++;
        } else {
            failed++;
        }

        int done = succeeded + failed;
        if (done % 50 == 0) {
            getContext().getLog().info("Progress: {}/{} controls done.", done, total);
        }

        sendMore();

        if (inFlight == 0 && pending.isEmpty()) {
            long seconds = (System.currentTimeMillis() - startedAtMillis) / 1000;
            getContext().getLog().info("Ingestion finished in {}s: {} saved, {} failed.",
                    seconds, succeeded, failed);
        }
        return this;
    }

    /** Sends controls until MAX_IN_FLIGHT are being processed or none are left. */
    private void sendMore() {
        while (inFlight < MAX_IN_FLIGHT && !pending.isEmpty()) {
            ControlRow row = pending.poll();
            embedder.tell(new EmbeddingActor.EmbedControl(row.id(), row.name(), row.content(), embeddedAdapter));
            inFlight++;
        }
    }

    // ---------- CSV reading ----------

    /**
     * Reads the NIST CSV and keeps only base controls (no "(" in the ID)
     * that are not withdrawn. Each chunk is "ID Name: control text".
     */
    private static List<ControlRow> loadControls(String csvPath) throws Exception {
        List<ControlRow> rows = new ArrayList<>();

        try (CSVReader reader = new CSVReader(
                Files.newBufferedReader(Path.of(csvPath), StandardCharsets.UTF_8))) {

            List<String[]> all = reader.readAll();

            // Find columns by header name (and strip a possible byte-order mark)
            String[] header = all.get(0);
            Map<String, Integer> col = new HashMap<>();
            for (int i = 0; i < header.length; i++) {
                col.put(header[i].replace("﻿", "").trim(), i);
            }
            int idCol = col.get("identifier");
            int nameCol = col.get("name");
            int textCol = col.get("control_text");

            for (String[] r : all.subList(1, all.size())) {
                if (r.length <= textCol) {
                    continue;
                }
                String id = r[idCol].trim();
                String name = r[nameCol].trim();
                String text = r[textCol].strip();

                if (id.isEmpty() || id.contains("(")) {
                    continue;   // skip enhancements like AC-2(1)
                }
                if (text.isEmpty() || text.startsWith("Withdrawn")) {
                    continue;   // skip withdrawn controls
                }
                rows.add(new ControlRow(id, name, id + " " + name + ": " + text));
            }
        }
        return rows;
    }
}
