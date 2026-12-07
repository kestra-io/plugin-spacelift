package io.kestra.plugin.spacelift.stacks;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.storages.kv.KVMetadata;
import io.kestra.core.storages.kv.KVValueAndMetadata;
import io.kestra.core.utils.IdUtils;
import io.kestra.core.utils.TestsUtils;
import io.kestra.plugin.spacelift.SpaceliftWireMock;
import io.kestra.plugin.spacelift.runs.RunState;
import io.kestra.plugin.spacelift.runs.RunType;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertThrows;

@KestraTest
@WireMockTest
class TriggerTest {
    @Inject
    private RunContextFactory runContextFactory;

    private static String runs(String... runs) {
        return """
            {"data":{"stack":{"runs":[%s]}}}""".formatted(String.join(",", runs));
    }

    private static String run(String id, String state) {
        return """
            {"id":"%s","state":"%s","finished":%s,"title":"Deploy","branch":"main","commit":{"hash":"abc"},"triggeredBy":null}""".formatted(id, state, List.of("FINISHED", "FAILED").contains(state));
    }

    private Trigger trigger(WireMockRuntimeInfo wm) {
        return triggerBuilder(wm).build();
    }

    private Trigger.TriggerBuilder<?, ?> triggerBuilder(WireMockRuntimeInfo wm) {
        return Trigger.builder()
            .id(IdUtils.create())
            .type(Trigger.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("infra-prod"))
            .fetchLogs(Property.ofValue(false))
            .interval(Duration.ofMinutes(1));
    }

    @Test
    void firesOncePerRunAndNotAgainOnTheNextPoll(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubSequence("query StackRuns", "runs",
            runs(run("R1", "FINISHED")),
            runs(run("R2", "FAILED"), run("R1", "FINISHED")),
            runs(run("R2", "FAILED"), run("R1", "FINISHED"))
        );
        var trigger = trigger(wm);
        var ctx = TestsUtils.mockTrigger(runContextFactory, trigger);

        var first = trigger.evaluate(ctx.getKey(), ctx.getValue());
        var second = trigger.evaluate(ctx.getKey(), ctx.getValue());
        var third = trigger.evaluate(ctx.getKey(), ctx.getValue());

        assertThat("first poll only records the baseline", first.isPresent(), is(false));
        assertThat(second.isPresent(), is(true));
        var output = second.get().getTrigger().getVariables();
        assertThat(output.get("runId"), is("R2"));
        assertThat(output.get("state"), is("FAILED"));
        assertThat(output.get("stackId"), is("infra-prod"));
        assertThat("the same run must not fire twice", third.isPresent(), is(false));
    }

    @Test
    void addsTheLogsOfTheFiredRunToTheOutput(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubSequence("query StackRuns", "logs",
            runs(run("R1", "FINISHED")),
            runs(run("R2", "FAILED"), run("R1", "FINISHED"))
        );
        SpaceliftWireMock.stubRunLog("FAILED", "Error: module not found\\n");
        var trigger = triggerBuilder(wm).fetchLogs(Property.ofValue(true)).build();
        var ctx = TestsUtils.mockTrigger(runContextFactory, trigger);

        trigger.evaluate(ctx.getKey(), ctx.getValue());
        var fired = trigger.evaluate(ctx.getKey(), ctx.getValue());

        var logsUri = fired.get().getTrigger().getVariables().get("logsUri");
        assertThat(logsUri.toString(), startsWith("kestra://"));
        assertThat(SpaceliftWireMock.lastRequest("query RunLogs").path("variables").path("run").asText(), is("R2"));
    }

    @Test
    void firesAgainWhenARunReachesAnotherWatchedState(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubSequence("query StackRuns", "progress",
            runs(run("R1", "FINISHED")),
            runs(run("R2", "PLANNING"), run("R1", "FINISHED")),
            runs(run("R2", "UNCONFIRMED"), run("R1", "FINISHED")),
            runs(run("R2", "FINISHED"), run("R1", "FINISHED"))
        );
        var trigger = triggerBuilder(wm).states(Property.ofValue(List.of(RunState.UNCONFIRMED, RunState.FINISHED))).build();
        var ctx = TestsUtils.mockTrigger(runContextFactory, trigger);

        trigger.evaluate(ctx.getKey(), ctx.getValue());
        var planning = trigger.evaluate(ctx.getKey(), ctx.getValue());
        var unconfirmed = trigger.evaluate(ctx.getKey(), ctx.getValue());
        var finished = trigger.evaluate(ctx.getKey(), ctx.getValue());

        assertThat("PLANNING is not a watched state", planning.isPresent(), is(false));
        assertThat("UNCONFIRMED is listed in states", unconfirmed.isPresent(), is(true));
        assertThat("each watched state of a run fires once", finished.isPresent(), is(true));
        assertThat(finished.get().getTrigger().getVariables().get("state"), is("FINISHED"));
    }

    @Test
    void ignoresUnconfirmedRunsByDefault(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubSequence("query StackRuns", "default-states",
            runs(run("R1", "FINISHED")),
            runs(run("R2", "UNCONFIRMED"), run("R1", "FINISHED")),
            runs(run("R2", "FINISHED"), run("R1", "FINISHED"))
        );
        var trigger = trigger(wm);
        var ctx = TestsUtils.mockTrigger(runContextFactory, trigger);

        trigger.evaluate(ctx.getKey(), ctx.getValue());
        var unconfirmed = trigger.evaluate(ctx.getKey(), ctx.getValue());
        var finished = trigger.evaluate(ctx.getKey(), ctx.getValue());

        assertThat(unconfirmed.isPresent(), is(false));
        assertThat(finished.isPresent(), is(true));
    }

    @Test
    void firesOldestRunFirstWhenSeveralMatch(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubSequence("query StackRuns", "burst",
            runs(run("R1", "FINISHED")),
            runs(run("R3", "FAILED"), run("R2", "FAILED"), run("R1", "FINISHED")),
            runs(run("R3", "FAILED"), run("R2", "FAILED"), run("R1", "FINISHED")),
            runs(run("R3", "FAILED"), run("R2", "FAILED"), run("R1", "FINISHED"))
        );
        var trigger = trigger(wm);
        var ctx = TestsUtils.mockTrigger(runContextFactory, trigger);

        trigger.evaluate(ctx.getKey(), ctx.getValue());
        var ids = List.of(
            trigger.evaluate(ctx.getKey(), ctx.getValue()).get().getTrigger().getVariables().get("runId"),
            trigger.evaluate(ctx.getKey(), ctx.getValue()).get().getTrigger().getVariables().get("runId")
        );

        assertThat(ids, is(List.of("R2", "R3")));
        assertThat(trigger.evaluate(ctx.getKey(), ctx.getValue()).isPresent(), is(false));
    }

    @Test
    void honoursTheConfiguredStates(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubSequence("query StackRuns", "states",
            runs(run("R1", "FINISHED")),
            runs(run("R3", "FINISHED"), run("R2", "FAILED"), run("R1", "FINISHED")),
            runs(run("R3", "FINISHED"), run("R2", "FAILED"), run("R1", "FINISHED"))
        );
        var failedOnly = Trigger.builder()
            .id(IdUtils.create())
            .type(Trigger.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("infra-prod"))
            .states(Property.ofValue(List.of(RunState.FAILED)))
            .build();
        var ctx = TestsUtils.mockTrigger(runContextFactory, failedOnly);

        failedOnly.evaluate(ctx.getKey(), ctx.getValue());
        var second = failedOnly.evaluate(ctx.getKey(), ctx.getValue());
        var third = failedOnly.evaluate(ctx.getKey(), ctx.getValue());

        assertThat(second.get().getTrigger().getVariables().get("runId"), is("R2"));
        assertThat(third.isPresent(), is(false));
    }

    @Test
    void forgetsRunsThatLeftTheRecentPage(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubSequence("query StackRuns", "pruning",
            runs(run("R1", "FINISHED")),
            runs(run("R2", "FINISHED")),
            runs(run("R2", "FINISHED"), run("R1", "FINISHED"))
        );
        var trigger = trigger(wm);
        var ctx = TestsUtils.mockTrigger(runContextFactory, trigger);

        trigger.evaluate(ctx.getKey(), ctx.getValue());
        var second = trigger.evaluate(ctx.getKey(), ctx.getValue());
        var third = trigger.evaluate(ctx.getKey(), ctx.getValue());

        assertThat(second.get().getTrigger().getVariables().get("runId"), is("R2"));
        assertThat("R1 was dropped from the watermark while it was off the page", third.get().getTrigger().getVariables().get("runId"), is("R1"));
    }

    @Test
    void failsInsteadOfRestartingWhenTheWatermarkCannotBeRead(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query StackRuns", runs(run("R1", "FAILED")));
        var trigger = trigger(wm);
        var ctx = TestsUtils.mockTrigger(runContextFactory, trigger);
        var flowId = ctx.getValue().getFlowId();
        var key = Trigger.watermarkKey(flowId, trigger.getId(), "infra-prod", RunType.TRACKED, List.of());
        ctx.getKey().getRunContext().namespaceKv(ctx.getValue().getNamespace()).put(key, new KVValueAndMetadata(new KVMetadata(null, (Instant) null), "not a list"));

        var error = assertThrows(IllegalStateException.class, () -> trigger.evaluate(ctx.getKey(), ctx.getValue()));

        assertThat(error.getMessage(), containsString("refusing to treat it as a first poll"));
    }

    @Test
    void keysTheWatermarkOnTheWatchedStatesWhateverTheirOrder() {
        var finished = Trigger.watermarkKey("flow", "trigger", "stack", RunType.TRACKED, List.of(RunState.FINISHED));
        var both = Trigger.watermarkKey("flow", "trigger", "stack", RunType.TRACKED, List.of(RunState.FINISHED, RunState.FAILED));
        var reversed = Trigger.watermarkKey("flow", "trigger", "stack", RunType.TRACKED, List.of(RunState.FAILED, RunState.FINISHED));

        assertThat(finished.equals(both), is(false));
        assertThat(both, is(reversed));
        assertThat(both.matches("[a-zA-Z0-9][a-zA-Z0-9._-]*"), is(true));
    }
}
