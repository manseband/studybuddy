package studybuddy.presentation.eval;

import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import studybuddy.application.StudyAgentFacade;
import studybuddy.domain.AgentResponse;
import studybuddy.domain.CreatedItem;
import studybuddy.domain.TraceStep;

/**
 * KUMA evaluation entry point (Stage 3): {@code java -jar studybuddy.jar --eval-session}.
 *
 * <p>The KUMA runner starts one process per test Case and sends one JSON line per Input on stdin,
 * such as {@code {"id":"1","input":"...","otlp":{...}}}. Each Input goes to the Study Coach (F09)
 * through the facade, like a message typed in the Coach tab, and one JSON line comes back on stdout:
 * {@code {"id":"1","output":"...","telemetry_export_ok":false}}. The facade, and with it the
 * Coach's conversation memory and the database, is created once, so every Input of a Case shares
 * one session. Traces are not exported, so {@code telemetry_export_ok} is always false.
 *
 * <p>stdout carries the JSON replies only; the Coach's steps and any diagnostics go to stderr.
 */
public final class EvalSession {

    /** The command-line argument that starts an evaluation session. */
    public static final String FLAG = "--eval-session";

    private final StudyAgentFacade facade;
    private final BufferedReader in;
    private final PrintStream out;
    private final PrintStream err;
    private final ObjectMapper mapper = new ObjectMapper();

    public EvalSession(StudyAgentFacade facade, InputStream in, PrintStream out, PrintStream err) {
        this.facade = facade;
        this.in = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        this.out = out;
        this.err = err;
    }

    /**
     * Runs the session on the real stdin and stdout. Anything else the application prints is moved
     * to stderr, so that stdout stays valid JSON lines.
     *
     * @return the process exit code
     */
    public static int runOnConsole(Supplier<StudyAgentFacade> facadeFactory) {
        PrintStream replies = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        System.setOut(System.err);
        try (StudyAgentFacade facade = facadeFactory.get()) {
            return new EvalSession(facade, System.in, replies, System.err).run();
        } catch (RuntimeException startup) {
            System.err.println("Evaluation session could not start: " + startup.getMessage());
            return 1;
        }
    }

    /**
     * Answers every Input until the end of input.
     *
     * @return 0 when the input ends normally; 1 if a request is malformed, the reply cannot be
     *         written or the application fails
     */
    public int run() {
        try {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                JsonNode request = mapper.readTree(line);
                String id = requiredText(request, "id");
                String output = answer(requiredText(request, "input"));
                ObjectNode reply = mapper.createObjectNode()
                        .put("id", id)
                        .put("output", output)
                        .put("telemetry_export_ok", false);
                out.println(mapper.writeValueAsString(reply));
                out.flush();
                if (out.checkError()) {
                    throw new IOException("The reply could not be written");
                }
            }
            return 0;
        } catch (IOException | RuntimeException failure) {
            err.println("Evaluation failed: " + failure.getMessage());
            return 1;
        }
    }

    /** One message to the Study Coach, with no course chosen (the only course is selected automatically). */
    private String answer(String input) {
        AgentResponse response;
        try {
            response = facade.askCoach(null, input, this::showStep);
        } catch (IllegalArgumentException rejected) {
            // An empty or over-long message: the Coach's own reply, as the GUI and CLI show it.
            return rejected.getMessage();
        }
        if (response.created().isEmpty()) {
            return response.text();
        }
        return response.text() + "\nCreated: "
                + response.created().stream().map(CreatedItem::label).collect(Collectors.joining(", "));
    }

    private void showStep(TraceStep step) {
        if (step.status() == TraceStep.Status.RUNNING) {
            err.println("  ... " + step.description());
        } else if (step.status() == TraceStep.Status.FAILED) {
            err.println("  ... failed: " + step.result());
        }
    }

    private static String requiredText(JsonNode request, String field) {
        JsonNode value = request.get(field);
        if (value == null || !value.isTextual()) {
            throw new IllegalArgumentException("Request has no text field \"" + field + "\"");
        }
        return value.asText();
    }
}
