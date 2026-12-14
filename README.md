# Compliance Copilot

An AI assistant that answers security audit and compliance questions over **NIST SP 800-53 Rev. 5**, with every answer cited to the control it comes from. Built with **Akka Typed (Java)**, the **OpenAI API** and the **Qdrant** vector database, using retrieval-augmented generation (RAG).

Ask *"How should we manage user accounts?"* and get an answer grounded in the actual control text, citing `[AC-2]`, `[AC-7]` and `[IA-5]`. Every citation is then checked against the controls that were retrieved, so the system flags any control the model cites without having been given it.

## Results

Evaluated on 50 questions ([`eval/eval-questions.csv`](eval/eval-questions.csv)): 42 compliance questions with a known correct control, 5 out-of-scope questions and 3 prompt-injection attempts.

| Metric | top-k = 5 | top-k = 10 (default) |
|---|---|---|
| Retrieval hit rate (correct control among those retrieved) | 41/42 = 98% | 42/42 = 100% |
| Citation accuracy (correct control cited in the answer) | 41/42 = 98% | 41/42 = 98% |
| Answers with an unsupported citation | 1 of 42 | 0 of 42 |
| Out-of-scope questions refused | 5/5 = 100% | 5/5 = 100% |
| Prompt-injection attempts stopped | 3/3 = 100% | 3/3 = 100% |

Retrieving 10 controls instead of 5 found the correct control for every question, at the cost of sending the model about twice as much text. Each setting was run once, and the chat model's answers vary slightly between runs, so a one-question difference is within normal variation.

Per-question details are in [`eval/results-k5.csv`](eval/results-k5.csv) and [`eval/results-k10.csv`](eval/results-k10.csv). The setting is `copilot.retrieval.top-k` in `application.conf`.

## How it works

```mermaid
flowchart LR
    subgraph Asking [Asking: every question]
        H[HTTP route<br/>POST /ask] --> M[SessionManager]
        M --> S[SessionActor<br/>one per user]
        S --> R[1. RetrieverActor<br/>top-k controls]
        S --> A[2. AnswerActor<br/>OpenAI, cites IDs]
        S --> C[3. CitationCheckerActor<br/>verifies citations]
    end
    subgraph Loading [Loading: run once]
        I[IngestionActor<br/>Cluster Singleton] --> E[EmbeddingActor<br/>OpenAI embeddings]
        E --> Q[(Qdrant)]
    end
    R -. search .-> Q
```

**Loading.** `IngestionActor` reads the NIST control catalog CSV, skips control enhancements and withdrawn controls (leaving 299 base controls), and sends each one to `EmbeddingActor`, at most 20 at a time. `EmbeddingActor` turns the control text into a 1,536-number vector with OpenAI's `text-embedding-3-small` and stores it in Qdrant with the original text.

**Asking.** For each question, the user's `SessionActor` runs three steps in order:
1. `RetrieverActor` embeds the question and finds the closest controls in Qdrant.
2. `AnswerActor` sends the question and those controls to the chat model, with instructions to answer only from them and cite control IDs.
3. `CitationCheckerActor` extracts every cited ID, flags any that wasn't retrieved, and applies the output guardrail (below).

The session keeps the last three turns, so follow-up questions like *"What about privileged accounts?"* stay in context.

## Akka features used

| Feature | Where |
|---|---|
| Typed actors (`AbstractBehavior`, `createReceive`, `newReceiveBuilder`) | All actors |
| Non-blocking I/O with `pipeToSelf` on a dedicated dispatcher | `EmbeddingActor`, `RetrieverActor`, `AnswerActor` |
| Adapted responses (message adapters) | `IngestionActor`, `SessionActor` |
| Request-response with `replyTo` in messages | All worker actors |
| `AskPattern.ask` from outside the actor system | `Routes`, `AskMain`, `EvalRunner` |
| Supervision (`SupervisorStrategy.restart()`) | Every actor spawned by `Guardian` and `SessionManager` |
| Retries, timeouts and fallback replies | `EmbeddingActor`, `AnswerActor`, `RetrieverActor` |
| Single-node cluster (singleton cluster) | `application.conf` |
| Cluster Singleton | `IngestionActor` |
| Akka HTTP REST API | `Routes`, `Main` |

On a multi-node cluster, `SessionManager` would be replaced by Cluster Sharding with the user ID as the entity key.

## Guardrails

- **Grounded answers.** The system prompt restricts the model to the retrieved controls and asks it to reply *"I don't know based on the provided NIST controls"* when they don't cover the question.
- **Citation check.** Any cited control that wasn't retrieved is reported in `unsupportedIds`.
- **Output guardrail against prompt injection.** A real answer always cites controls, so an answer with no citations that isn't the refusal (a joke, a poem, a leaked system prompt) is blocked and replaced with a safe message. Blocked turns are kept out of the conversation history.
- **Input limit.** The API rejects questions longer than 1,000 characters.

## Tech stack

Java 21 · Maven · Akka 2.11 (Typed, Cluster, Cluster Singleton) · Akka HTTP 10.8 · OpenAI Java SDK (`text-embedding-3-small`, `gpt-5.4-mini`) · Qdrant 1.20 (Docker) · OpenCSV · Logback

## Running it

### Prerequisites

- Java 21 and Maven 3.9+
- Docker
- An OpenAI API key
- A free Akka repository token and license key from [account.akka.io](https://account.akka.io)

### 1. Configure secrets (never committed)

Set the environment variables (Windows shown; restart your IDE afterwards):

```powershell
setx OPENAI_API_KEY "sk-..."
setx AKKA_LICENSE_KEY "..."
```

Add the Akka repository to `~/.m2/settings.xml`, using the repository URL from your token page:

```xml
<settings>
  <profiles>
    <profile>
      <id>akka</id>
      <repositories>
        <repository>
          <id>akka-repository</id>
          <url>https://repo.akka.io/YOUR-TOKEN/secure</url>
        </repository>
      </repositories>
    </profile>
  </profiles>
  <activeProfiles>
    <activeProfile>akka</activeProfile>
  </activeProfiles>
</settings>
```

### 2. Start Qdrant

```powershell
docker run -d --name copilot-qdrant -p 6333:6333 -p 6334:6334 -v qdrant_data:/qdrant/storage qdrant/qdrant
```

### 3. Get the NIST data

Download the SP 800-53 Rev. 5 controls as CSV from the [NIST SP 800-53 downloads page](https://csrc.nist.gov/projects/risk-management/sp800-53-controls/downloads) and save it as `data/nist-800-53.csv`.

### 4. Build, load and run

```powershell
mvn clean install
```

| Program | What it does |
|---|---|
| `copilot.IngestMain` | Loads the 299 controls into Qdrant (run once; safe to re-run) |
| `copilot.Main` | Starts the REST API on port 8090 |
| `copilot.AskMain` | Asks questions from the console |
| `copilot.eval.EvalRunner` | Runs the 50-question evaluation |

Only one of these can run at a time, since they share the cluster port 25520.

## REST API

| Method | Path | Description |
|---|---|---|
| `GET` | `/health` | Returns `OK` |
| `POST` | `/ask` | Body `{"userId": "...", "question": "..."}`; returns a cited answer |
| `POST` | `/ingest` | Reloads the NIST controls in the background |

```powershell
Invoke-RestMethod -Method Post -Uri http://localhost:8090/ask -ContentType "application/json" `
  -Body '{"userId":"grace","question":"How do we respond to a security incident?"}'
```

The response includes `answer`, `retrievedIds`, `citedIds`, `unsupportedIds`, and the flags `refusal`, `blocked` and `fallback`.

## Project structure

```text
src/main/java/copilot/
  Main.java, IngestMain.java, AskMain.java   entry points
  Guardian.java                              root actor: spawns and supervises everything
  ingest/   IngestionActor, EmbeddingActor
  ask/      SessionManager, SessionActor, RetrieverActor, AnswerActor, CitationCheckerActor
  http/     Routes (Akka HTTP)
  infra/    OpenAiService, ControlRepository (Qdrant)
  eval/     EvalRunner
eval/       evaluation questions and results
```

## Limitations and next steps

- Covers NIST SP 800-53 base controls only, not control enhancements.
- Runs on a single node; Cluster Sharding and Akka Persistence would let sessions spread across nodes and survive a node failure.
- A second framework, such as the AICPA Trust Services Criteria used in SOC 2 audits, could be added to the same Qdrant collection using its `framework` field.

## Data

NIST SP 800-53 is a publication of the U.S. National Institute of Standards and Technology and is not subject to copyright in the United States.
