package copilot.infra;

import copilot.Control;

import java.util.List;

/**
 * Quick check that Qdrant works together with OpenAI embeddings.
 * Docker's copilot-qdrant container must be running.
 * In NetBeans: right-click this file -> Run File (Shift+F6).
 */
public class QdrantSmokeTest {

    public static void main(String[] args) {
        OpenAiService openAi = new OpenAiService();
        ControlRepository repo = new ControlRepository();

        // 1. Create the collection if needed
        repo.init();
        System.out.println("Collection ready: " + ControlRepository.COLLECTION);

        // 2. Save one real control (Step 4's ingestion will overwrite it, not duplicate it)
        String id = "AC-2";
        String name = "Account Management";
        String content = "AC-2 Account Management: Define and document the types of accounts "
                + "allowed and specifically prohibited for use within the system; assign account "
                + "managers; require conditions for group and role membership.";
        repo.save(id, name, content, openAi.embed(content));
        System.out.println("Saved " + id + ". Points in collection: " + repo.count());

        // 3. Search with a question that doesn't use the same words
        String question = "Who should be allowed to have user logins on our systems?";
        List<Control> results = repo.search(openAi.embed(question), 5);
        System.out.println("Search for: " + question);
        for (Control c : results) {
            System.out.printf("  %s  %s  (score %.3f)%n", c.controlId(), c.name(), c.score());
        }
    }
}
