package io.kestra.plugin.spacelift.runs;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import io.kestra.core.utils.IdUtils;
import io.kestra.plugin.spacelift.SpaceliftWireMock;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

@KestraTest
@WireMockTest
class ChangesTest {
    @Inject
    private RunContextFactory runContextFactory;

    private Changes.ChangesBuilder<?, ?> builder(WireMockRuntimeInfo wm) {
        return Changes.builder()
            .id(IdUtils.create())
            .type(Changes.class.getName())
            .endpoint(Property.ofValue(wm.getHttpBaseUrl()))
            .apiKeyId(Property.ofValue("key-id"))
            .apiKeySecret(Property.ofValue("secret"))
            .stackId(Property.ofValue("infra-prod"))
            .runId(Property.ofValue("R1"));
    }

    @Test
    void flattensTheResourcesAndMapsTheCounts(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query RunDetails", """
            {"data":{"stack":{"run":{"delta":{"addCount":1,"changeCount":0,"deleteCount":2,"importCount":0,"moveCount":1},
              "changesV3":[
                {"resources":[
                  {"address":"aws_s3_bucket.logs","previousAddress":"","metadata":{"type":"DELETE","result":"PLANNED","moved":false}},
                  {"address":"aws_s3_bucket.audit","previousAddress":"aws_s3_bucket.old_audit","metadata":{"type":"SOMETHING_NEW","result":"PLANNED","moved":true}}]},
                {"resources":[
                  {"address":"aws_iam_role.app","previousAddress":null,"metadata":{"type":"ADD","result":"PLANNED","moved":false}}]}]}}}}""");

        var output = builder(wm).build().run(runContextFactory.of());

        assertThat(output.getAddCount(), is(1));
        assertThat(output.getDeleteCount(), is(2));
        assertThat(output.getMoveCount(), is(1));
        assertThat(output.getResources().size(), is(3));
        var deleted = output.getResources().getFirst();
        assertThat(deleted.getAddress(), is("aws_s3_bucket.logs"));
        assertThat(deleted.getPreviousAddress(), is(nullValue()));
        assertThat(deleted.getAction(), is(ChangeType.DELETE));
        assertThat(deleted.getResult(), is("PLANNED"));
        var moved = output.getResources().get(1);
        assertThat(moved.getPreviousAddress(), is("aws_s3_bucket.old_audit"));
        assertThat(moved.getAction(), is(ChangeType.UNKNOWN));
        assertThat(moved.getMoved(), is(true));
        assertThat(output.getResources().getLast().getAction(), is(ChangeType.ADD));
    }

    @Test
    void leavesTheCountsEmptyForARunThatIsNotPlannedYet(WireMockRuntimeInfo wm) throws Exception {
        SpaceliftWireMock.stubSession();
        SpaceliftWireMock.stubOperation("query RunDetails", """
            {"data":{"stack":{"run":{"delta":null,"changesV3":[]}}}}""");

        var output = builder(wm).build().run(runContextFactory.of());

        assertThat(output.getDeleteCount(), is(nullValue()));
        assertThat(output.getResources().isEmpty(), is(true));
    }
}
