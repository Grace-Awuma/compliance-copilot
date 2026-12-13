package copilot;

import akka.actor.typed.ActorSystem;

/**
 * Starts Compliance Copilot AND loads the NIST controls into Qdrant.
 * Run once with right-click -> Run File (stop Main first: both use port 25520).
 * Safe to re-run: controls are overwritten, not duplicated.
 */
public class IngestMain {

    public static void main(String[] args) {
        ActorSystem<Void> system = ActorSystem.create(
                Guardian.create(true, sessionManager -> { }), "CopilotSystem");
        system.log().info("Ingestion run started. Watch for 'Ingestion finished', then press Stop.");
    }
}
