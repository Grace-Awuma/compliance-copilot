package copilot.ask;

import copilot.CborSerializable;

import java.util.List;

/**
 * The final answer the user gets back for one question.
 *
 * @param question       what was asked
 * @param answer         the model's answer (or a fallback message)
 * @param retrievedIds   the controls found in Qdrant and given to the model
 * @param citedIds       the control IDs the answer cites
 * @param unsupportedIds cited IDs that were NOT in the retrieved set (should be empty)
 * @param fallback       true if a service failed and this is a fallback message
 */
public record CopilotAnswer(String question,
                            String answer,
                            List<String> retrievedIds,
                            List<String> citedIds,
                            List<String> unsupportedIds,
                            boolean fallback) implements CborSerializable {
}
