package io.kestra.plugin.spacelift.runs;

import com.fasterxml.jackson.databind.JsonNode;
import io.kestra.core.runners.RunContext;
import io.kestra.plugin.spacelift.SpaceliftClient;

import java.io.BufferedWriter;
import java.io.FileWriter;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;

public final class RunLogs {
    private static final String HISTORY_FIELDS = "state history { state hasLogs stateVersion }";
    private static final String LOGS_QUERY = """
        query RunLogs($stack: ID!, $run: ID!, $state: RunState!, $version: Int, $token: String) {
          stack(id: $stack) {
            run(id: $run) {
              logs(state: $state, stateVersion: $version, token: $token, sanitize: true) { expired deleted hasMore nextToken messages { message } }
            }
          }
        }""";

    private RunLogs() {
    }

    // Writes the logs of the given phases, oldest first, to one file in internal storage. An empty phase list means every phase that has logs.
    static Logs.Output fetch(RunContext runContext, SpaceliftClient client, String stackId, String runId, List<RunState> phases) throws Exception {
        var run = AbstractRunTask.readRun(client, stackId, runId, HISTORY_FIELDS);
        var history = new ArrayList<JsonNode>();
        run.path("history").forEach(history::add);
        // Spacelift lists the transitions newest first.
        Collections.reverse(history);

        var file = runContext.workingDir().createTempFile(".log").toFile();
        var included = new LinkedHashSet<String>();
        var lineCount = 0L;
        try (var writer = new BufferedWriter(new FileWriter(file, StandardCharsets.UTF_8))) {
            for (var entry : history) {
                var phase = entry.path("state").asText();
                var isWanted = phases.isEmpty() || RunState.of(phase).filter(phases::contains).isPresent();
                if (!entry.path("hasLogs").asBoolean(false) || !isWanted) {
                    continue;
                }

                var lines = writePhase(runContext, client, writer, stackId, runId, phase, entry.hasNonNull("stateVersion") ? entry.get("stateVersion").asInt() : null);
                if (lines > 0) {
                    included.add(phase);
                    lineCount += lines;
                }
            }
        }

        runContext.logger().info("Stored {} log lines from {} phases of run {} on stack {}.", lineCount, included.size(), runId, stackId);
        return Logs.Output.builder()
            .uri(runContext.storage().putFile(file))
            .runId(runId)
            .state(run.path("state").asText(null))
            .phases(List.copyOf(included))
            .lineCount(lineCount)
            .build();
    }

    // The run result matters more than its logs, so a failure here is logged and the logs are left out.
    public static URI fetchOrWarn(RunContext runContext, SpaceliftClient client, String stackId, String runId) {
        try {
            return fetch(runContext, client, stackId, runId, List.of()).getUri();
        } catch (Exception e) {
            runContext.logger().warn("Could not fetch the logs of run {} on stack {}, the run result is returned without them. Reason: {}", runId, stackId, e.getMessage());
            return null;
        }
    }

    private static long writePhase(RunContext runContext, SpaceliftClient client, Writer writer, String stackId, String runId, String phase, Integer version) throws Exception {
        var lines = 0L;
        var hasHeader = false;
        String token = null;
        do {
            var variables = new HashMap<String, Object>();
            variables.put("stack", stackId);
            variables.put("run", runId);
            variables.put("state", phase);
            variables.put("version", version);
            variables.put("token", token);

            var logs = client.query(LOGS_QUERY, variables).path("stack").path("run").path("logs");
            if (logs.isMissingNode() || logs.isNull()) {
                return lines;
            }
            if (logs.path("expired").asBoolean(false) || logs.path("deleted").asBoolean(false)) {
                runContext.logger().warn("The logs of phase {} of run {} are no longer kept by Spacelift, so they are left out.", phase, runId);
                return lines;
            }

            for (var message : logs.path("messages")) {
                var text = message.path("message").asText("");
                if (text.isEmpty()) {
                    continue;
                }
                if (!hasHeader) {
                    writer.write("=== %s ===\n".formatted(phase));
                    hasHeader = true;
                }
                writer.write(text);
                if (!text.endsWith("\n")) {
                    writer.write("\n");
                }
                lines += text.lines().count();
            }

            // An empty page or a repeated token would loop forever, so both end the paging.
            var next = logs.path("nextToken").asText(null);
            var isProgressing = !logs.path("messages").isEmpty() && next != null && !next.equals(token);
            token = logs.path("hasMore").asBoolean(false) && isProgressing ? next : null;
        } while (token != null);
        return lines;
    }
}
