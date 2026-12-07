package io.kestra.plugin.spacelift.stacks;

import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.runners.RunContextFactory;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

@KestraTest
class AbstractStackTaskTest {
    @Inject
    private RunContextFactory runContextFactory;

    @Test
    void urlIgnoresTrailingSlashOnEndpoint() throws Exception {
        var runContext = runContextFactory.of();

        assertThat(AbstractStackTask.url(runContext, Property.ofValue("https://acme.app.spacelift.io/"), "s1/run/r1"), is("https://acme.app.spacelift.io/stack/s1/run/r1"));
        assertThat(AbstractStackTask.url(runContext, Property.ofValue("https://acme.app.spacelift.io"), "s1"), is("https://acme.app.spacelift.io/stack/s1"));
    }
}
