package copilot.ask;

import akka.actor.typed.ActorRef;
import akka.actor.typed.Behavior;
import akka.actor.typed.DispatcherSelector;
import akka.actor.typed.javadsl.AbstractBehavior;
import akka.actor.typed.javadsl.ActorContext;
import akka.actor.typed.javadsl.Behaviors;
import akka.actor.typed.javadsl.Receive;
import copilot.CborSerializable;
import copilot.Control;
import copilot.infra.ControlRepository;
import copilot.infra.OpenAiService;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * Step 1 of answering: finds the TOP_K controls closest in meaning to the question.
 * Embeds the question with OpenAI, then searches Qdrant (both on the blocking pool).
 */
public class RetrieverActor extends AbstractBehavior<RetrieverActor.Command> {

    // ---------- Messages ----------

    public interface Command extends CborSerializable {}

    /** Request: find controls for this question. */
    public record Retrieve(String question, ActorRef<Retrieved> replyTo) implements Command {}

    /** Reply: the controls found, or an error message (error is null on success). */
    public record Retrieved(List<Control> controls, String error) implements CborSerializable {}

    /** Internal: the search finished. */
    private record SearchFinished(Retrieve request, List<Control> controls, Throwable error)
            implements Command {}

    public static final int TOP_K = 5;
    private static final int TIMEOUT_SECONDS = 20;

    // ---------- Setup ----------

    private final OpenAiService openAi;
    private final ControlRepository repo;
    private final Executor blocking;

    public static Behavior<Command> create(OpenAiService openAi, ControlRepository repo) {
        return Behaviors.setup(context -> new RetrieverActor(context, openAi, repo));
    }

    private RetrieverActor(ActorContext<Command> context, OpenAiService openAi, ControlRepository repo) {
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
                .onMessage(Retrieve.class, this::onRetrieve)
                .onMessage(SearchFinished.class, this::onSearchFinished)
                .build();
    }

    private Behavior<Command> onRetrieve(Retrieve msg) {
        CompletableFuture<List<Control>> work = CompletableFuture
                .supplyAsync(() -> repo.search(openAi.embed(msg.question()), TOP_K), blocking)
                .orTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS);

        getContext().pipeToSelf(work, (controls, error) -> new SearchFinished(msg, controls, error));
        return this;
    }

    private Behavior<Command> onSearchFinished(SearchFinished done) {
        if (done.error() == null) {
            done.request().replyTo().tell(new Retrieved(done.controls(), null));
        } else {
            getContext().getLog().error("Retrieval failed: {}", done.error().getMessage());
            done.request().replyTo().tell(new Retrieved(List.of(), done.error().getMessage()));
        }
        return this;
    }
}
