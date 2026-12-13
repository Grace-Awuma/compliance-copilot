package copilot.http;

import akka.actor.typed.ActorSystem;
import akka.actor.typed.javadsl.AskPattern;
import akka.http.javadsl.marshallers.jackson.Jackson;
import akka.http.javadsl.model.StatusCodes;
import akka.http.javadsl.server.AllDirectives;
import akka.http.javadsl.server.Route;
import copilot.CopilotRefs;
import copilot.Guardian;
import copilot.ask.CopilotAnswer;
import copilot.ask.SessionManager;
import copilot.ingest.IngestionActor;

import java.time.Duration;
import java.util.concurrent.CompletionStage;

/**
 * The REST API:
 *   GET  /health  -> "OK"
 *   POST /ask     -> {"userId": "...", "question": "..."}  returns a cited answer as JSON
 *   POST /ingest  -> starts loading the NIST CSV into Qdrant (runs in the background)
 */
public class Routes extends AllDirectives {

    private static final Duration ASK_TIMEOUT = Duration.ofSeconds(120);

    private final ActorSystem<?> system;
    private final CopilotRefs refs;

    public Routes(ActorSystem<?> system, CopilotRefs refs) {
        this.system = system;
        this.refs = refs;
    }

    public Route routes() {
        return concat(
                path("health", () -> get(() -> complete("OK"))),
                path("ask", () -> post(() ->
                        entity(Jackson.unmarshaller(AskRequest.class), this::ask))),
                path("ingest", () -> post(this::ingest))
        );
    }

    private Route ask(AskRequest req) {
        if (req.question() == null || req.question().isBlank()) {
            return complete(StatusCodes.BAD_REQUEST, "The 'question' field is required.");
        }
        int maxLength = system.settings().config().getInt("copilot.http.max-question-length");
        if (req.question().length() > maxLength) {
            return complete(StatusCodes.BAD_REQUEST,
                    "The question is too long (maximum " + maxLength + " characters).");
        }
        String userId = (req.userId() == null || req.userId().isBlank()) ? "anonymous" : req.userId();

        // AskPattern.ask: send a message to an actor from outside the actor system
        // and get the reply back as a CompletionStage
        CompletionStage<CopilotAnswer> answer = AskPattern.ask(
                refs.sessions(),
                replyTo -> new SessionManager.Ask(userId, req.question(), replyTo),
                ASK_TIMEOUT,
                system.scheduler());

        return onSuccess(answer, a -> complete(StatusCodes.OK, a, Jackson.marshaller()));
    }

    private Route ingest() {
        refs.ingestion().tell(new IngestionActor.StartIngestion(Guardian.CSV_PATH));
        return complete(StatusCodes.ACCEPTED, "Ingestion started. Watch the log for 'Ingestion finished'.");
    }
}
