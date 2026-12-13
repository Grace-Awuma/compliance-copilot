package copilot.ask;

import akka.actor.typed.ActorRef;
import akka.actor.typed.Behavior;
import akka.actor.typed.javadsl.AbstractBehavior;
import akka.actor.typed.javadsl.ActorContext;
import akka.actor.typed.javadsl.Behaviors;
import akka.actor.typed.javadsl.Receive;
import copilot.CborSerializable;
import copilot.Control;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * One actor per user. For each question it runs the three steps in order:
 *   1. RetrieverActor        -> the closest controls
 *   2. AnswerActor           -> a cited answer
 *   3. CitationCheckerActor  -> flags unsupported citations
 * then replies to the asker and remembers the turn as conversation history.
 *
 * Questions are handled one at a time; extra questions wait in a queue.
 * The workers reply in their own message types, which message adapters
 * translate into this actor's Command type.
 */
public class SessionActor extends AbstractBehavior<SessionActor.Command> {

    // ---------- Messages ----------

    public interface Command extends CborSerializable {}

    /** Request: answer this question and reply to replyTo. */
    public record Ask(String question, ActorRef<CopilotAnswer> replyTo) implements Command {}

    // Worker replies, wrapped by message adapters
    private record WrappedRetrieved(RetrieverActor.Retrieved result) implements Command {}
    private record WrappedGenerated(AnswerActor.Generated result) implements Command {}
    private record WrappedChecked(CitationCheckerActor.Checked result) implements Command {}

    private static final int HISTORY_TURNS = 3;

    // ---------- State ----------

    private final String userId;
    private final ActorRef<RetrieverActor.Command> retriever;
    private final ActorRef<AnswerActor.Command> answerer;
    private final ActorRef<CitationCheckerActor.Command> checker;

    private final ActorRef<RetrieverActor.Retrieved> retrievedAdapter;
    private final ActorRef<AnswerActor.Generated> generatedAdapter;
    private final ActorRef<CitationCheckerActor.Checked> checkedAdapter;

    private final Deque<Ask> waiting = new ArrayDeque<>();
    private final List<String> history = new ArrayList<>();

    private Ask current;                    // the question being worked on (null = idle)
    private List<Control> currentControls;  // what the retriever found for it

    // ---------- Setup ----------

    public static Behavior<Command> create(String userId,
                                           ActorRef<RetrieverActor.Command> retriever,
                                           ActorRef<AnswerActor.Command> answerer,
                                           ActorRef<CitationCheckerActor.Command> checker) {
        return Behaviors.setup(context ->
                new SessionActor(context, userId, retriever, answerer, checker));
    }

    private SessionActor(ActorContext<Command> context, String userId,
                         ActorRef<RetrieverActor.Command> retriever,
                         ActorRef<AnswerActor.Command> answerer,
                         ActorRef<CitationCheckerActor.Command> checker) {
        super(context);
        this.userId = userId;
        this.retriever = retriever;
        this.answerer = answerer;
        this.checker = checker;
        this.retrievedAdapter = context.messageAdapter(RetrieverActor.Retrieved.class, WrappedRetrieved::new);
        this.generatedAdapter = context.messageAdapter(AnswerActor.Generated.class, WrappedGenerated::new);
        this.checkedAdapter = context.messageAdapter(CitationCheckerActor.Checked.class, WrappedChecked::new);
        context.getLog().info("Session started for user '{}'", userId);
    }

    // ---------- Message handling ----------

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Ask.class, this::onAsk)
                .onMessage(WrappedRetrieved.class, this::onRetrieved)
                .onMessage(WrappedGenerated.class, this::onGenerated)
                .onMessage(WrappedChecked.class, this::onChecked)
                .build();
    }

    private Behavior<Command> onAsk(Ask msg) {
        waiting.add(msg);
        if (current == null) {
            startNext();
        }
        return this;
    }

    /** Step 1: send the next waiting question to the retriever. */
    private void startNext() {
        current = waiting.poll();
        if (current == null) {
            return;
        }
        getContext().getLog().info("[{}] Question: {}", userId, current.question());
        retriever.tell(new RetrieverActor.Retrieve(current.question(), retrievedAdapter));
    }

    /** Step 2: controls found, ask the answer actor. */
    private Behavior<Command> onRetrieved(WrappedRetrieved wrapped) {
        RetrieverActor.Retrieved result = wrapped.result();
        if (result.error() != null) {
            finish("The search service is unavailable right now. Please try again shortly.",
                    List.of(), List.of(), List.of(), false, false, true);
            return this;
        }
        currentControls = result.controls();
        answerer.tell(new AnswerActor.Generate(current.question(), currentControls,
                List.copyOf(history), generatedAdapter));
        return this;
    }

    /** Step 3: answer written, check its citations (skip for fallback messages). */
    private Behavior<Command> onGenerated(WrappedGenerated wrapped) {
        AnswerActor.Generated result = wrapped.result();
        if (result.fallback()) {
            finish(result.answer(), ids(currentControls), List.of(), List.of(), false, false, true);
            return this;
        }
        checker.tell(new CitationCheckerActor.Check(result.answer(), currentControls, checkedAdapter));
        return this;
    }

    /** Done: reply to the asker. */
    private Behavior<Command> onChecked(WrappedChecked wrapped) {
        CitationCheckerActor.Checked result = wrapped.result();
        finish(result.answer(), ids(currentControls), result.citedIds(), result.unsupportedIds(),
                result.refusal(), result.blocked(), false);
        return this;
    }

    /** Sends the final answer, records the turn in history, and starts the next question. */
    private void finish(String answer, List<String> retrievedIds, List<String> citedIds,
                        List<String> unsupportedIds, boolean refusal, boolean blocked, boolean fallback) {
        current.replyTo().tell(new CopilotAnswer(current.question(), answer,
                retrievedIds, citedIds, unsupportedIds, refusal, blocked, fallback));

        // Keep failed and blocked turns out of the history, so an injection
        // attempt can't carry over into later questions
        if (!fallback && !blocked) {
            history.add("Q: " + current.question() + "\nA: " + answer);
            if (history.size() > HISTORY_TURNS) {
                history.remove(0);
            }
        }

        current = null;
        currentControls = null;
        startNext();
    }

    private static List<String> ids(List<Control> controls) {
        if (controls == null) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        for (Control c : controls) {
            ids.add(c.controlId());
        }
        return ids;
    }
}
