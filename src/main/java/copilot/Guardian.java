package copilot;

import akka.actor.typed.ActorRef;
import akka.actor.typed.Behavior;
import akka.actor.typed.SupervisorStrategy;
import akka.actor.typed.javadsl.Behaviors;
import akka.cluster.typed.Cluster;
import akka.cluster.typed.ClusterSingleton;
import akka.cluster.typed.SingletonActor;
import copilot.ask.AnswerActor;
import copilot.ask.CitationCheckerActor;
import copilot.ask.RetrieverActor;
import copilot.ask.SessionManager;
import copilot.infra.ControlRepository;
import copilot.infra.OpenAiService;
import copilot.ingest.EmbeddingActor;
import copilot.ingest.IngestionActor;

import java.util.function.Consumer;

/**
 * Root actor. Creates the shared helpers, spawns every worker actor under
 * supervision, runs ingestion as a Cluster Singleton, and hands the
 * entry-point actors to whoever started the system (HTTP server or console).
 */
public class Guardian {

    public static final String CSV_PATH = "data/nist-800-53.csv";

    /**
     * @param runIngestion true to load the CSV into Qdrant on startup
     * @param onReady      called once with the entry-point actors
     */
    public static Behavior<Void> create(boolean runIngestion, Consumer<CopilotRefs> onReady) {
        return Behaviors.setup(context -> {
            Cluster cluster = Cluster.get(context.getSystem());
            context.getLog().info("Compliance Copilot started. Node address: {}",
                    cluster.selfMember().address());

            // Shared helpers (plain classes, not actors)
            OpenAiService openAi = new OpenAiService();
            ControlRepository repo = new ControlRepository();
            repo.init();   // create the Qdrant collection if it's missing

            // ----- Loading side -----
            ActorRef<EmbeddingActor.Command> embedder = context.spawn(
                    supervised(EmbeddingActor.create(openAi, repo)), "embedder");

            // Cluster Singleton: exactly ONE ingestion actor in the whole cluster,
            // however many nodes run. We get back a proxy that routes to it.
            ActorRef<IngestionActor.Command> ingestion = ClusterSingleton.get(context.getSystem())
                    .init(SingletonActor.of(supervised(IngestionActor.create(embedder)), "ingestion"));

            // ----- Asking side -----
            ActorRef<RetrieverActor.Command> retriever = context.spawn(
                    supervised(RetrieverActor.create(openAi, repo)), "retriever");
            ActorRef<AnswerActor.Command> answerer = context.spawn(
                    supervised(AnswerActor.create(openAi)), "answerer");
            ActorRef<CitationCheckerActor.Command> checker = context.spawn(
                    supervised(CitationCheckerActor.create()), "citation-checker");
            ActorRef<SessionManager.Command> sessionManager = context.spawn(
                    supervised(SessionManager.create(retriever, answerer, checker)), "sessions");

            if (runIngestion) {
                ingestion.tell(new IngestionActor.StartIngestion(CSV_PATH));
            }

            onReady.accept(new CopilotRefs(sessionManager, ingestion));
            return Behaviors.empty();
        });
    }

    /** Supervision: if the actor throws, restart it instead of stopping it. */
    private static <T> Behavior<T> supervised(Behavior<T> behavior) {
        return Behaviors.supervise(behavior).onFailure(SupervisorStrategy.restart());
    }
}
