package copilot;

import akka.actor.typed.ActorRef;
import akka.actor.typed.ActorSystem;
import akka.actor.typed.javadsl.AskPattern;
import copilot.ask.CopilotAnswer;
import copilot.ask.SessionManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Ask Compliance Copilot questions from the NetBeans Output window.
 * Run with right-click -> Run File (stop any other run first: port 25520).
 * Type a question in the input line at the bottom of the Output window and
 * press Enter. Type "quit" to stop.
 *
 * Uses AskPattern.ask: asking an actor from OUTSIDE the actor system.
 */
public class AskMain {

    private static final String USER_ID = "grace";

    public static void main(String[] args) throws Exception {
        CompletableFuture<CopilotRefs> ready = new CompletableFuture<>();
        ActorSystem<Void> system = ActorSystem.create(
                Guardian.create(false, ready::complete), "CopilotSystem");

        ActorRef<SessionManager.Command> sessions = ready.get(30, TimeUnit.SECONDS).sessions();

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        System.out.println();
        System.out.println("Compliance Copilot is ready. Ask a question, or type quit.");

        while (true) {
            System.out.print("> ");
            System.out.flush();
            String line = in.readLine();
            if (line == null || line.trim().equalsIgnoreCase("quit")) {
                break;
            }
            String question = line.trim();
            if (question.isEmpty()) {
                continue;
            }

            CopilotAnswer answer = AskPattern.<SessionManager.Command, CopilotAnswer>ask(
                            sessions,
                            replyTo -> new SessionManager.Ask(USER_ID, question, replyTo),
                            Duration.ofSeconds(120),
                            system.scheduler())
                    .toCompletableFuture()
                    .get();

            print(answer);
        }

        System.out.println("Shutting down.");
        system.terminate();
    }

    private static void print(CopilotAnswer a) {
        System.out.println();
        System.out.println(a.answer());
        System.out.println();
        System.out.println("  Retrieved:   " + a.retrievedIds());
        System.out.println("  Cited:       " + a.citedIds());
        System.out.println("  Unsupported: " + (a.unsupportedIds().isEmpty() ? "none" : a.unsupportedIds()));
        if (a.refusal()) {
            System.out.println("  (refusal: the controls don't cover this question)");
        }
        if (a.blocked()) {
            System.out.println("  (blocked: the answer had no citations, possible prompt injection)");
        }
        if (a.fallback()) {
            System.out.println("  (fallback message: a service failed)");
        }
        System.out.println();
    }
}
