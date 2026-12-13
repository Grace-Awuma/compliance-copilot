package copilot;

import akka.actor.typed.ActorRef;
import copilot.ask.SessionManager;
import copilot.ingest.IngestionActor;

/**
 * The two actors the outside world talks to, handed over by the Guardian
 * once the system is ready (to the HTTP server or the console).
 *
 * @param sessions  where questions go
 * @param ingestion the ingestion Cluster Singleton (a proxy to it)
 */
public record CopilotRefs(ActorRef<SessionManager.Command> sessions,
                          ActorRef<IngestionActor.Command> ingestion) {
}
