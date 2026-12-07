# Kestra Spacelift Plugin

## What

- Provides plugin components under `io.kestra.plugin.spacelift`.
- Tasks and a trigger for Spacelift stacks, in `io.kestra.plugin.spacelift.stacks`.

## Why

- Flows need to list, manage and run Spacelift stacks, and to react when a run fails or waits for a confirmation, without calling the GraphQL API by hand.

## How

### Architecture

Single-module plugin. Source packages under `io.kestra.plugin`:

- `spacelift`: shared connection code, no tasks.
- `spacelift.stacks`: tasks and the trigger.

The plugin talks to the Spacelift GraphQL endpoint (`<endpoint>/graphql`) with Kestra's HTTP client. Tests use WireMock, there is no Docker service.

### Key Plugin Classes

- `io.kestra.plugin.spacelift.SpaceliftClient`: exchanges the API key secret or OIDC token for a session token (renewed when it expires), posts GraphQL documents, maps HTTP and GraphQL errors to actionable messages.
- `io.kestra.plugin.spacelift.SpaceliftConnectionInterface`: connection properties shared by `AbstractSpaceliftTask` and the trigger.
- `io.kestra.plugin.spacelift.stacks.List`, `Get`, `Create`, `Update`, `Delete`, `Lock`, `Unlock`, `Run`
- `io.kestra.plugin.spacelift.stacks.Trigger`: polling trigger, keeps delivered `runId:state` entries in the namespace KV store, so a run fires once per watched state.

### Project Structure

```
plugin-spacelift/
├── src/main/java/io/kestra/plugin/spacelift/
│   └── stacks/
├── src/test/java/io/kestra/plugin/spacelift/
├── src/main/resources/doc/io.kestra.plugin.spacelift.md
├── build.gradle
└── README.md
```

## Local rules

- Base the wording on the implemented packages and classes, not on template README text.
- A task state follows the run state: see `RunState.taskState` and the how-to doc before changing it.

## References

- https://kestra.io/docs/plugin-developer-guide
- https://kestra.io/docs/plugin-developer-guide/contribution-guidelines
