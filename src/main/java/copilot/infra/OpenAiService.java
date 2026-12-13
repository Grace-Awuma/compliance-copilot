package copilot.infra;

import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.embeddings.EmbeddingCreateParams;
import com.openai.models.embeddings.EmbeddingModel;

import java.util.ArrayList;
import java.util.List;

/**
 * Plain helper class (NOT an actor) that wraps the two OpenAI calls the
 * project needs. Actors call embed() and chat(); they never talk to the
 * OpenAI SDK directly.
 *
 * These calls are slow (hundreds of milliseconds), so actors must run them
 * on a separate thread pool and use pipeToSelf. Never call them directly
 * inside an actor's message handler.
 */
public class OpenAiService {

    /** Embedding model: 1536 numbers per text, matching the Qdrant collection size. */
    public static final int EMBEDDING_SIZE = 1536;

    /**
     * Chat model. Read from the OPENAI_CHAT_MODEL environment variable if set,
     * otherwise this default. If OpenAI says "model not found", check
     * https://developers.openai.com/api/docs/models and set a current small model.
     */
    private static final String DEFAULT_CHAT_MODEL = "gpt-5.4-mini";

    private final OpenAIClient client;
    private final String chatModel;

    public OpenAiService() {
        // Reads the API key from the OPENAI_API_KEY environment variable
        this.client = OpenAIOkHttpClient.fromEnv();
        String fromEnv = System.getenv("OPENAI_CHAT_MODEL");
        this.chatModel = (fromEnv != null && !fromEnv.isBlank()) ? fromEnv : DEFAULT_CHAT_MODEL;
    }

    /** Turns text into a vector of 1536 numbers. */
    public List<Float> embed(String text) {
        EmbeddingCreateParams params = EmbeddingCreateParams.builder()
                .model(EmbeddingModel.TEXT_EMBEDDING_3_SMALL)
                .input(text)
                .build();

        List<? extends Number> raw = client.embeddings().create(params)
                .data().get(0).embedding();

        // Qdrant wants floats, so convert whatever number type the SDK returns
        List<Float> vector = new ArrayList<>(raw.size());
        for (Number n : raw) {
            vector.add(n.floatValue());
        }
        return vector;
    }

    /** Sends a system prompt and a user prompt to the chat model and returns its answer. */
    public String chat(String systemPrompt, String userPrompt) {
        ChatCompletionCreateParams params = ChatCompletionCreateParams.builder()
                .model(chatModel)
                .addSystemMessage(systemPrompt)
                .addUserMessage(userPrompt)
                .build();

        return client.chat().completions().create(params)
                .choices().get(0).message().content().orElse("");
    }

    public String chatModelName() {
        return chatModel;
    }
}
