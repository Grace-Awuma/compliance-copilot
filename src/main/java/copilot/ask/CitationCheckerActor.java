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
 * Step 3 of answering: checks the answer's citations.
 * Finds every control ID the answer cites and flags any that was NOT among
 * the retrieved controls, meaning the model cited something it wasn't given.
 *
 * This is fast, pure Java work, so it runs directly in the actor (no pipeToSelf).
 */
public class CitationCheckerActor extends AbstractBehavior<CitationCheckerActor.Command> {

    // ---------- Messages ----------

    public interface Command extends CborSerializable {}

    /** Request: check this answer against the controls that were retrieved. */
    public record Check(String answer, List<Control> retrieved, ActorRef<Checked> replyTo)
            implements Command {}

    /** Reply: which IDs were cited, and which of those were not supported. */
    public record Checked(String answer, List<String> citedIds, List<String> unsupportedIds)
            implements CborSerializable {}

    /** Matches control IDs like AC-2, SC-7, IA-2(1). */
    private static final Pattern CONTROL_ID = Pattern.compile("\\b[A-Z]{2}-\\d{1,2}(?:\\(\\d{1,2}\\))?");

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
        // Every distinct ID the answer mentions, in order of appearance
        Set<String> cited = new LinkedHashSet<>();
        Matcher m = CONTROL_ID.matcher(msg.answer());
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

        msg.replyTo().tell(new Checked(msg.answer(), new ArrayList<>(cited), unsupported));
        return this;
    }
}
