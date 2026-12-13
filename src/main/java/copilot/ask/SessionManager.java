package copilot.ask;

import akka.actor.typed.ActorRef;
import akka.actor.typed.Behavior;
import akka.actor.typed.SupervisorStrategy;
import akka.actor.typed.javadsl.AbstractBehavior;
import akka.actor.typed.javadsl.ActorContext;
import akka.actor.typed.javadsl.Behaviors;
import akka.actor.typed.javadsl.Receive;
import copilot.CborSerializable;

import java.util.HashMap;
import java.util.Map;

/**
 * Entry point for questions. Keeps one SessionActor per user (a child actor),
 * creating it the first time that user asks something, then forwards the question.
 *
 * On a multi-node cluster this is what Cluster Sharding would replace,
 * with the user ID as the entity key.
 */
public class SessionManager extends AbstractBehavior<SessionManager.Command> {

    // ---------- Messages ----------

    public interface Command extends CborSerializable {}

    /** Request: this user asks this question; the answer goes to replyTo. */
    public record Ask(String userId, String question, ActorRef<CopilotAnswer> replyTo)
            implements Command {}

    // ---------- State ----------

    private final ActorRef<RetrieverActor.Command> retriever;
    private final ActorRef<AnswerActor.Command> answerer;
    private final ActorRef<CitationCheckerActor.Command> checker;
    private final Map<String, ActorRef<SessionActor.Command>> sessions = new HashMap<>();

    // ---------- Setup ----------

    public static Behavior<Command> create(ActorRef<RetrieverActor.Command> retriever,
                                           ActorRef<AnswerActor.Command> answerer,
                                           ActorRef<CitationCheckerActor.Command> checker) {
        return Behaviors.setup(context -> new SessionManager(context, retriever, answerer, checker));
    }

    private SessionManager(ActorContext<Command> context,
                           ActorRef<RetrieverActor.Command> retriever,
                           ActorRef<AnswerActor.Command> answerer,
                           ActorRef<CitationCheckerActor.Command> checker) {
        super(context);
        this.retriever = retriever;
        this.answerer = answerer;
        this.checker = checker;
    }

    // ---------- Message handling ----------

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Ask.class, this::onAsk)
                .build();
    }

    private Behavior<Command> onAsk(Ask msg) {
        ActorRef<SessionActor.Command> session = sessions.computeIfAbsent(msg.userId(), this::spawnSession);
        session.tell(new SessionActor.Ask(msg.question(), msg.replyTo()));
        return this;
    }

    /** Creates a supervised session actor for a new user. */
    private ActorRef<SessionActor.Command> spawnSession(String userId) {
        // Actor names allow only certain characters, so clean the user ID
        String safeName = "session-" + userId.replaceAll("[^A-Za-z0-9_-]", "_") + "-" + sessions.size();
        return getContext().spawn(
                Behaviors.supervise(SessionActor.create(userId, retriever, answerer, checker))
                        .onFailure(SupervisorStrategy.restart()),
                safeName);
    }
}
