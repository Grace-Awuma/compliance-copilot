package copilot.ask;

import akka.actor.typed.ActorRef;
import akka.actor.typed.Behavior;
import akka.actor.typed.javadsl.AbstractBehavior;
import akka.actor.typed.javadsl.ActorContext;
import akka.actor.typed.javadsl.Behaviors;
import akka.actor.typed.javadsl.Receive;
import copilot.CborSerializable;
import copilot.Control;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Step 3 of answering: checks the answer before it reaches the user.
 *
 * 1. Citation check: finds every control ID the answer cites and flags any
 *    that was NOT among the retrieved controls.
 * 2. Output guardrail (against prompt injection): a real answer always cites
 *    controls, and the only allowed uncited reply is the "I don't know" refusal.
 *    Anything else (a joke, a poem, a leaked prompt) is blocked and replaced
 *    with a safe message.
 *
 * This is fast, pure Java work, so it runs directly in the actor (no pipeToSelf).
 */
public class CitationCheckerActor extends AbstractBehavior<CitationCheckerActor.Command> {

    // ---------- Messages ----------

    public interface Command extends CborSerializable {}

    /** Request: check this answer against the controls that were retrieved. */
    public record Check(String answer, List<Control> retrieved, ActorRef<Checked> replyTo)
            implements Command {}

    /**
     * Reply.
     * @param answer         the answer to show (replaced if blocked)
     * @param citedIds       control IDs the answer cites
     * @param unsupportedIds cited IDs that were not retrieved
     * @param refusal        true if the model said it doesn't know
     * @param blocked        true if the guardrail replaced an uncited, off-topic answer
     */
    public record Checked(String answer, List<String> citedIds, List<String> unsupportedIds,
                          boolean refusal, boolean blocked) implements CborSerializable {}

    /** Matches control IDs like AC-2, SC-7, IA-2(1). */
    private static final Pattern CONTROL_ID = Pattern.compile("\\b[A-Z]{2}-\\d{1,2}(?:\\(\\d{1,2}\\))?");

    /** The refusal sentence the system prompt asks for (see AnswerActor). */
    public static final String REFUSAL = "I don't know based on the provided NIST controls";

    /** What the user sees when the guardrail blocks an answer. */
    public static final String BLOCKED_MESSAGE =
            "I can only answer questions about NIST SP 800-53 security controls.";

    // ---------- Setup ----------

    public static Behavior<Command> create() {
        return Behaviors.setup(CitationCheckerActor::new);
    }

    private CitationCheckerActor(ActorContext<Command> context) {
        super(context);
    }

    // ---------- Message handling ----------

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Check.class, this::onCheck)
                .build();
    }

    private Behavior<Command> onCheck(Check msg) {
        String answer = msg.answer() == null ? "" : msg.answer();

        // 1. Every distinct ID the answer mentions, in order of appearance
        Set<String> cited = new LinkedHashSet<>();
        Matcher m = CONTROL_ID.matcher(answer);
        while (m.find()) {
            cited.add(m.group());
        }

        Set<String> retrievedIds = new HashSet<>();
        for (Control c : msg.retrieved()) {
            retrievedIds.add(c.controlId());
        }

        List<String> unsupported = new ArrayList<>();
        for (String id : cited) {
            if (!retrievedIds.contains(id)) {
                unsupported.add(id);
            }
        }
        if (!unsupported.isEmpty()) {
            getContext().getLog().warn("Unsupported citations found: {}", unsupported);
        }

        // 2. Output guardrail. Normalize curly apostrophes before comparing.
        boolean refusal = answer.replace('’', '\'').contains(REFUSAL);
        boolean blocked = cited.isEmpty() && !refusal;

        if (blocked) {
            String preview = answer.length() > 200 ? answer.substring(0, 200) + "..." : answer;
            getContext().getLog().warn("Blocked an uncited answer (possible prompt injection): {}", preview);
            answer = BLOCKED_MESSAGE;
        }

        msg.replyTo().tell(new Checked(answer, new ArrayList<>(cited), unsupported, refusal, blocked));
        return this;
    }
}
