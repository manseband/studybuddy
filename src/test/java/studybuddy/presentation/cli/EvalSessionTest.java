package studybuddy.presentation.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import studybuddy.ai.LLMException;
import studybuddy.ai.LLMResponse;
import studybuddy.ai.ToolCall;
import studybuddy.application.StudyAgentFacade;
import studybuddy.presentation.eval.EvalSession;

/** The KUMA evaluation entry point: one JSON line in, one JSON line out, one Coach session per process. */
class EvalSessionTest {

    @TempDir
    Path dir;

    private CliTestApp app;
    private final ObjectMapper mapper = new ObjectMapper();
    private long courseId;
    private String out;
    private String err;

    @BeforeEach
    void setUp() throws IOException {
        app = new CliTestApp(dir.resolve("eval.db"));
        StudyAgentFacade facade = app.facade();
        courseId = facade.createCourse("EECS3311", "Software Design").getId();
        facade.uploadMaterial(courseId, Files.writeString(dir.resolve("patterns.txt"),
                "The Facade pattern gives one simple interface to a whole subsystem. ".repeat(20)));
    }

    @AfterEach
    void tearDown() {
        app.close();
    }

    private int run(String stdin) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int code = new EvalSession(app.facade(), new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8)).run();
        out = stdout.toString(StandardCharsets.UTF_8);
        err = stderr.toString(StandardCharsets.UTF_8);
        return code;
    }

    private static String request(String id, String input) {
        return "{\"id\":\"" + id + "\",\"input\":\"" + input + "\",\"otlp\":{\"OTEL_EXPORTER_OTLP_TRACES_ENDPOINT\":"
                + "\"http://127.0.0.1:4318/v1/traces\"}}\n";
    }

    private List<JsonNode> replies() throws IOException {
        List<JsonNode> replies = new java.util.ArrayList<>();
        for (String line : out.strip().split("\n")) {
            replies.add(mapper.readTree(line));
        }
        return replies;
    }

    @Test
    void eachInputGetsOneJsonLineWithItsIdAndTheCoachsAnswer() throws IOException {
        app.llm.enqueueText("Hello! How can I help you study?");
        app.llm.enqueueText("You said hello.");

        assertEquals(0, run(request("1", "hello") + request("2", "what did I say?")), err);

        List<JsonNode> replies = replies();
        assertEquals(2, replies.size());
        assertEquals("1", replies.get(0).get("id").asText());
        assertEquals("Hello! How can I help you study?", replies.get(0).get("output").asText());
        assertFalse(replies.get(0).get("telemetry_export_ok").asBoolean());
        assertEquals("2", replies.get(1).get("id").asText());
        assertEquals("You said hello.", replies.get(1).get("output").asText());
    }

    @Test
    void laterInputsSeeTheEarlierConversation() {
        app.llm.enqueueText("Hello!");
        app.llm.enqueueText("You said hello.");

        assertEquals(0, run(request("1", "hello") + request("2", "what did I say?")), err);

        assertEquals("hello", app.llm.lastRequest().messages().get(0).text());
    }

    @Test
    void theOnlyCourseIsSelectedWithoutAsking() {
        app.llm.enqueueText("Here is your plan.");

        assertEquals(0, run(request("1", "help me study")), err);

        assertTrue(app.llm.lastRequest().systemText().contains("Selected course: #" + courseId), "course selected");
    }

    @Test
    void createdItemsAreListedAfterTheAnswerAndStepsGoToStderr() throws IOException {
        app.llm.enqueue(LLMResponse.toolCalls(new ToolCall("1", "generate_flashcards",
                Map.of("courseId", courseId, "count", 5))));
        app.llm.enqueueText("{\"cards\": [{\"front\": \"Front\", \"back\": \"Back\", \"excerpt\": 1, \"concept\": null}]}");
        app.llm.enqueueText("Your deck is ready.");

        assertEquals(0, run(request("1", "Make me flashcards")), err);

        assertEquals("Your deck is ready.\nCreated: Deck #1 (1 cards)", replies().get(0).get("output").asText());
        assertTrue(err.contains("... Generating 5-card flashcard deck"), err);
        assertFalse(out.contains("..."), out);
    }

    @Test
    void anEmptyMessageGetsTheCoachsReplyWithoutAModelCall() throws IOException {
        assertEquals(0, run(request("1", "   ")), err);

        assertEquals("Please enter a message.", replies().get(0).get("output").asText());
        assertEquals(0, app.llm.getRequests().size());
    }

    @Test
    void aModelFailureStillReturnsTheCoachsAnswer() throws IOException {
        app.llm.enqueueFailure(new LLMException("rate limited", true));

        assertEquals(0, run(request("1", "help")), err);

        assertTrue(replies().get(0).get("output").asText().contains("unavailable"), out);
    }

    @Test
    void unicodeInputAndOutputSurviveTheRoundTrip() throws IOException {
        app.llm.enqueueText("Ça marche — très bien.");

        assertEquals(0, run(request("1", "Explique le patron Façade")), err);

        assertEquals("Ça marche — très bien.", replies().get(0).get("output").asText());
        assertEquals("Explique le patron Façade", app.llm.lastRequest().messages().get(0).text());
    }

    @Test
    void blankLinesAreSkippedAndEndOfInputEndsTheSession() {
        assertEquals(0, run("\n\n"));

        assertEquals("", out);
    }

    @Test
    void aMalformedRequestStopsTheSessionWithAnError() {
        assertEquals(1, run("this is not json\n"));

        assertEquals("", out);
        assertTrue(err.contains("Evaluation failed"), err);
    }

    @Test
    void aRequestWithoutAnIdStopsTheSessionWithAnError() {
        assertEquals(1, run("{\"input\":\"hello\"}\n"));

        assertTrue(err.contains("\"id\""), err);
        assertEquals(0, app.llm.getRequests().size());
    }
}
