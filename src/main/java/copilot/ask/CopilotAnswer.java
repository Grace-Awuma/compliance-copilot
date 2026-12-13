package copilot.ask;

import copilot.CborSerializable;

import java.util.List;

/**
 * The final answer the user gets back for one question.
 *
 * @param question       what was asked
 * @param answer         the answer shown to the user (or a safe/fallback message)
 * @param retrievedIds   the controls found in Qdrant and given to the model
 * @param citedIds       the control IDs the answer cites
 * @param unsupportedIds cited IDs that were NOT in the retrieved set (should be empty)
 * @param refusal        true if the model said the controls don't answer the question
 * @param blocked        true if the output guardrail blocked an uncited, off-topic answer
 * @param fallback       true if a service failed and this is a fallback message
 */
public record CopilotAnswer(String question,
                            String answer,
                            List<String> retrievedIds,
                            List<String> citedIds,
                            List<String> unsupportedIds,
                            boolean refusal,
                            boolean blocked,
                            boolean fallback) implements CborSerializable {
}
