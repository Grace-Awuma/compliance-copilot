package copilot;

/**
 * One NIST control as it comes back from a Qdrant search.
 * It travels inside actor messages, so it implements CborSerializable.
 *
 * @param controlId e.g. "AC-2"
 * @param name      e.g. "Account Management"
 * @param content   the chunk text that was embedded (ID + name + control text)
 * @param score     similarity to the question (higher = closer)
 */
public record Control(String controlId, String name, String content, float score)
        implements CborSerializable {
}
