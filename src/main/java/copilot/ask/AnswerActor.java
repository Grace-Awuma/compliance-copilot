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
import copilot.infra.OpenAiService;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * Step 2 of answering: sends the question plus the retrieved controls to the
 * chat model, with instructions to answer ONLY from those controls and cite them.
 *
 * Fault tolerance: each attempt has a timeout; a failed attempt is retried up to
 * MAX_ATTEMPTS times, and after that the actor replies with a fallback message
 * instead of leaving the user waiting.
 */
public class AnswerActor extends AbstractBehavior<AnswerActor.Command> {

    // ---------- Messages ----------

    public interface Command extends CborSerializable {}

    /** Request: answer this question using these controls (history = earlier turns, may be empty). */
    public record Generate(String question, List<Control> controls, List<String> history,
                           ActorRef<Generated> replyTo) implements Command {}

    /** Reply: the answer text; fallback = true if the model could not be reached. */
    public record Generated(String answer, boolean fallback) implements CborSerializable {}

    /** Internal: one attempt finished (answer is null if error is set). */
    private record AttemptFinished(Generate request, int attempt, String answer, Throwable error)
            implements Command {}

    private static final int MAX_ATTEMPTS = 3;
    private static final int TIMEOUT_SECONDS = 45;
    private static final int MAX_CHARS_PER_CONTROL = 4000;

    public static final String FALLBACK_MESSAGE =
            "The answer service is unavailable right now. Please try again shortly.";

    private static final String SYSTEM_PROMPT = """
            You are Compliance Copilot, an assistant for security audit and compliance questions.
            Answer ONLY using the NIST SP 800-53 controls provided in the user message.
            Cite every claim with its control ID in square brackets, like [AC-2].
            Only cite control IDs that appear in the provided controls.
            If the provided controls do not answer the question, reply exactly:
            "I don't know based on the provided NIST controls."
            Keep the answer concise: at most 200 words.
            """;

    // ---------- Setup ----------

    private final OpenAiService openAi;
    private final Executor blocking;

    public static Behavior<Command> create(OpenAiService openAi) {
        return Behaviors.setup(context -> new AnswerActor(context, openAi));
    }

    private AnswerActor(ActorContext<Command> context, OpenAiService openAi) {
        super(context);
        this.openAi = openAi;
        this.blocking = context.getSystem().dispatchers()
                .lookup(DispatcherSelector.fromConfig("blocking-io-dispatcher"));
    }

    // ---------- Message handling ----------

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Generate.class, this::onGenerate)
                .onMessage(AttemptFinished.class, this::onAttemptFinished)
                .build();
    }

    private Behavior<Command> onGenerate(Generate msg) {
        startAttempt(msg, 1);
        return this;
    }

    private void startAttempt(Generate msg, int attempt) {
        String userPrompt = buildUserPrompt(msg);

        CompletableFuture<String> work = CompletableFuture
                .supplyAsync(() -> openAi.chat(SYSTEM_PROMPT, userPrompt), blocking)
                .orTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS);

        getContext().pipeToSelf(work,
                (answer, error) -> new AttemptFinished(msg, attempt, answer, error));
    }

    private Behavior<Command> onAttemptFinished(AttemptFinished done) {
        Generate request = done.request();

        if (done.error() == null) {
            request.replyTo().tell(new Generated(done.answer(), false));

        } else if (done.attempt() < MAX_ATTEMPTS) {
            getContext().getLog().warn("Answer attempt {} failed, retrying: {}",
                    done.attempt(), done.error().getMessage());
            startAttempt(request, done.attempt() + 1);

        } else {
            getContext().getLog().error("Answer failed after {} attempts: {}",
                    MAX_ATTEMPTS, done.error().getMessage());
            request.replyTo().tell(new Generated(FALLBACK_MESSAGE, true));
        }
        return this;
    }

    /** Builds the user message: earlier turns (if any), the controls, then the question. */
    private static String buildUserPrompt(Generate msg) {
        StringBuilder sb = new StringBuilder();

        if (!msg.history().isEmpty()) {
            sb.append("Earlier in this conversation:\n");
            for (String turn : msg.history()) {
                sb.append(turn).append("\n");
            }
            sb.append("\n");
        }

        sb.append("Controls:\n");
        for (Control c : msg.controls()) {
            String text = c.content();
            if (text.length() > MAX_CHARS_PER_CONTROL) {
                text = text.substring(0, MAX_CHARS_PER_CONTROL) + " ...";
            }
            sb.append("[").append(c.controlId()).append("] ").append(text).append("\n\n");
        }

        sb.append("Question: ").append(msg.question());
        return sb.toString();
    }
}
