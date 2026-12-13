package copilot;

import akka.actor.typed.ActorSystem;
import akka.http.javadsl.Http;
import copilot.http.Routes;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Starts Compliance Copilot with its REST API. Run with F6.
 * The port is set in application.conf (copilot.http.port).
 */
public class Main {

    public static void main(String[] args) throws Exception {
        CompletableFuture<CopilotRefs> ready = new CompletableFuture<>();
        ActorSystem<Void> system = ActorSystem.create(
                Guardian.create(false, ready::complete), "CopilotSystem");

        CopilotRefs refs = ready.get(30, TimeUnit.SECONDS);
        int port = system.settings().config().getInt("copilot.http.port");

        Http.get(system)
                .newServerAt("localhost", port)
                .bind(new Routes(system, refs).routes())
                .whenComplete((binding, error) -> {
                    if (error == null) {
                        system.log().info("HTTP server online at http://localhost:{}/  (POST /ask, POST /ingest, GET /health)", port);
                    } else {
                        system.log().error("Could not start HTTP server on port {}: {}", port, error.getMessage());
                        system.terminate();
                    }
                });
    }
}
