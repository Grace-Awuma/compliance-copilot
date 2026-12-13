package copilot;

import akka.actor.typed.ActorSystem;

/** Starts Compliance Copilot normally (no ingestion). Run with F6. */
public class Main {

    public static void main(String[] args) {
        ActorSystem<Void> system = ActorSystem.create(
                Guardian.create(false, sessionManager -> { }), "CopilotSystem");
        system.log().info("ActorSystem '{}' is running. Press Stop in NetBeans to end it.",
                system.name());
    }
}
