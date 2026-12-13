package copilot.http;

/**
 * JSON body of POST /ask, for example:
 * {"userId": "grace", "question": "How should we manage user accounts?"}
 */
public record AskRequest(String userId, String question) {
}
