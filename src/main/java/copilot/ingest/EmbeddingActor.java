package copilot.ingest;

import akka.actor.typed.ActorRef;
import akka.actor.typed.Behavior;
import akka.actor.typed.DispatcherSelector;
import akka.actor.typed.javadsl.AbstractBehavior;
import akka.actor.typed.javadsl.ActorContext;
import akka.actor.typed.javadsl.Behaviors;
import akka.actor.typed.javadsl.Receive;
import copilot.CborSerializable;
import copilot.infra.ControlRepository;
import copilot.infra.OpenAiService;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Embeds ONE control with OpenAI and saves it in Qdrant, then replies.
 *
 * The OpenAI and Qdrant calls are slow, so they run on the separate
 * "blocking-io-dispatcher" thread pool, and the result comes back to this
 * actor as a message through pipeToSelf. The actor itself never waits.
 * A failed attempt is retried up to MAX_ATTEMPTS times before giving up.
 */
public class EmbeddingActor extends AbstractBehavior<EmbeddingActor.Command> {

    // ---------- Messages ----------

    /** Every message this actor accepts. */
    public interface Command extends CborSerializable {}

    /** Request: embed and save this control, then reply to replyTo. */
    public record EmbedControl(String controlId, String name, String content,
                               ActorRef<Embedded> replyTo) implements Command {}

    /** Reply: whether the control was saved. */
    public record Embedded(String controlId, boolean success, String error)
            implements CborSerializable {}

    /** Internal: the slow work finished (error is null on success). */
    private record AttemptFinished(EmbedControl request, int attempt, Throwable error)
            implements Command {}

    private static final int MAX_ATTEMPTS = 3;

    // ---------- Setup ----------

    private final OpenAiService openAi;
    private final ControlRepository repo;
    private final Executor blocking;

    public static Behavior<Command> create(OpenAiService openAi, ControlRepository repo) {
        return Behaviors.setup(context -> new EmbeddingActor(context, openAi, repo));
    }

    private EmbeddingActor(ActorContext<Command> context, OpenAiService openAi, ControlRepository repo) {
        super(context);
        this.openAi = openAi;
        this.repo = repo;
        this.blocking = context.getSystem().dispatchers()
                .lookup(DispatcherSelector.fromConfig("blocking-io-dispatcher"));
    }

    // ---------- Message handling ----------

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(EmbedControl.class, this::onEmbedControl)
                .onMessage(AttemptFinished.class, this::onAttemptFinished)
                .build();
    }

    private Behavior<Command> onEmbedControl(EmbedControl msg) {
        startAttempt(msg, 1);
        return this;
    }

    /** Runs embed + save on the blocking pool; the result arrives later as AttemptFinished. */
    private void startAttempt(EmbedControl msg, int attempt) {
        CompletableFuture<Void> work = CompletableFuture.runAsync(() -> {
            List<Float> vector = openAi.embed(msg.content());
            repo.save(msg.controlId(), msg.name(), msg.content(), vector);
        }, blocking);

        getContext().pipeToSelf(work, (ignored, error) -> new AttemptFinished(msg, attempt, error));
    }

    private Behavior<Command> onAttemptFinished(AttemptFinished done) {
        EmbedControl request = done.request();

        if (done.error() == null) {
            request.replyTo().tell(new Embedded(request.controlId(), true, null));

        } else if (done.attempt() < MAX_ATTEMPTS) {
            getContext().getLog().warn("Embedding {} failed on attempt {}, retrying: {}",
                    request.controlId(), done.attempt(), done.error().getMessage());
            startAttempt(request, done.attempt() + 1);

        } else {
            getContext().getLog().error("Embedding {} failed after {} attempts: {}",
                    request.controlId(), MAX_ATTEMPTS, done.error().getMessage());
            request.replyTo().tell(new Embedded(request.controlId(), false, done.error().getMessage()));
        }
        return this;
    }
}
