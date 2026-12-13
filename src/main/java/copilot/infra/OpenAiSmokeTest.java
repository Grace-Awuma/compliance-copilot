package copilot.infra;

import java.util.List;

/**
 * Quick check that OpenAI works before any actor uses it.
 * In NetBeans: right-click this file -> Run File (Shift+F6).
 * Each run costs a tiny fraction of a cent.
 */
public class OpenAiSmokeTest {

    public static void main(String[] args) {
        OpenAiService openAi = new OpenAiService();

        // 1. Embedding
        List<Float> vector = openAi.embed("Account management controls");
        System.out.println("Embedding OK: " + vector.size() + " numbers (expected 1536)");
        System.out.println("First 3 values: " + vector.subList(0, 3));

        // 2. Chat
        System.out.println("Chat model: " + openAi.chatModelName());
        String answer = openAi.chat(
                "You are a helpful assistant. Answer in one sentence.",
                "What does NIST SP 800-53 control AC-2 cover?");
        System.out.println("Chat OK: " + answer);
    }
}
