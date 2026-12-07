# How to use the Spacelift plugin

This plugin lets Kestra list, manage, lock and run [Spacelift](https://spacelift.io/) stacks, review, confirm, discard and retry their runs, and read run logs, through the Spacelift GraphQL API. It also starts flows when a run needs attention. See the [Spacelift API documentation](https://docs.spacelift.io/integrations/api) for the underlying API.

## Authentication

Every task takes the connection properties below. The trigger takes the same ones except `oidcToken`, because `oidcToken()` needs a running execution, so a trigger authenticates with `apiKeySecret`.

- `endpoint` (required): URL of your account, for example `https://my-account.app.spacelift.io`.
- `apiKeyId` (required): ID of a Spacelift API key.
- `apiKeySecret` ([secret](https://kestra.io/docs/concepts/secret)): secret of that key.
- `oidcToken` (secret): OIDC token used instead of the secret, see below.

On a task, set exactly one of `apiKeySecret` or `oidcToken`. Setting both or neither fails the task with an explicit error. Store the values as [secrets](https://kestra.io/docs/concepts/secret) or set them once with [plugin defaults](https://kestra.io/docs/workflow-components/plugin-defaults).

The plugin exchanges the secret for a short-lived session token on every run and renews it during long waits. The token is never stored or logged. A `401` means the key id or secret is wrong, a `403` means the key has no role on the space of the stack.

### OIDC-based API keys

With the Kestra OIDC issuer, no Spacelift secret is stored in Kestra:

```yaml
apiKeyId: "{{ secret('SPACELIFT_OIDC_KEY_ID') }}"
oidcToken: "{{ oidcToken(audience='my-account.app.spacelift.io') }}"
```

In Spacelift, create an API key of type OIDC with the Kestra issuer URL, the same audience as in `oidcToken()` and a subject expression matching the whole Kestra subject, for example `^tenant:prod:namespace:team\.network:flow:.*$`. Give the key roles only on the spaces of the team that uses it. If the Spacelift account restricts allowed audiences, add the audience to the allowed audiences. If Spacelift rejects the token, check the issuer, the audience and the subject expression. The token is rendered again on every exchange. It requires the Kestra OIDC issuer (Enterprise 2.1 or later) and a Spacelift plan that supports OIDC-based API keys.

## Tasks

### Stacks (`io.kestra.plugin.spacelift.stacks`)

- `List`: lists stacks. `filters` narrow the result on the Spacelift side: `repository` (written `owner/repo`, matched exactly), `name` (matched exactly), `labels`, `state`, `branch`, `space` (space IDs such as `root`), `projectRoot`, `commit`, `vendor`, `workerPool`, `administrative`, `locked`, `drifted`, `search` and raw `predicates`. Several values of one filter match any, different filters must all match. `limit` caps the count and `fetchType` is `FETCH`, `FETCH_ONE`, `STORE` or `NONE`. Each row has `id`, `name`, `state`, `repository` (as `owner/repository`, so it can feed the `repository` filter), `branch`, `projectRoot`, `labels`, `space`, `trackedCommit`, `isDrifted`, `blockingRunId`, `administrative` and `locked`.
- `Get`: returns the same fields for one `stackId`.
- `Create`: needs `name`, `repository` (written `owner/repository`, split at the last slash so GitLab subgroups work), `branch` and `provider` such as `GITHUB`. `vendor` picks the tool (Terraform when unset, `OPENTOFU` and so on, Pulumi, Kubernetes, Ansible and CloudFormation need their settings in `input.vendorConfig`) and `manageState` defaults to `true`. Other settings of the Spacelift `StackInput`, such as the settings of a Pulumi or Kubernetes stack, go in `input`. Do not set a VCS integration for a GitHub repository, Spacelift refuses it.
- `Update`: needs `stackId`. Spacelift replaces the whole definition on update, so the task reads the current one and sends it back with your changes. The current vendor configuration is read and sent back too, because Spacelift would otherwise reset the stack to Terraform. A partial `input.vendorConfig`, such as only the `version`, is merged into it. The vendor cannot be changed after creation.
- `Delete`: deletes a stack. `destroyResources: true` also destroys the resources it manages.
- `Lock` and `Unlock`: lock a stack with an optional `note`, or release it.
- `Run`: starts a `TRACKED` or `PROPOSED` run, optionally on a `commitSha`. With `wait: true` it polls every `pollFrequency` (at least 1 second), tolerates a few consecutive transient failures (rate limiting, server errors, timeouts), and returns once Spacelift reports the run as finished or on `UNCONFIRMED`. If the stack has autodeploy, `UNCONFIRMED` is not final and the wait goes on. After `maxDuration` (1 hour by default) the task fails and the run keeps running in Spacelift. The task `timeout` instead kills the task and cancels the run, as long as it lands while the task waits for the run. With `fetchLogs` (default `true`) and `wait: true`, the logs of the run are stored in internal storage once the wait is over, also for a `FAILED` run, and returned as `logsUri`. A failure to fetch the logs is logged and does not fail the task.

### Runs (`io.kestra.plugin.spacelift.runs`)

Run tasks name the run they act on, there is no implicit latest run except in `Logs`.

- `List`: lists the `TRACKED` (default) or `PROPOSED` runs of a `stackId`, newest first, following the `before` cursor of Spacelift. `states` filters after reading, `limit` caps the count and `fetchType` is `FETCH`, `FETCH_ONE`, `STORE` or `NONE`. Each row has `id`, `state`, `type`, `title`, `branch`, `commit`, `createdAt`, `triggeredBy`, `finished`, `canRetry`, `needsApproval`, `isMostRecent`, `driftDetection`, `addCount`, `changeCount`, `deleteCount` and `url`. The counts are absent until the run is planned.
- `Get`: returns the same fields for one `runId`.
- `Changes`: returns the add, change, delete, import and move counts of a run, and its `resources` with `address`, `previousAddress`, `action`, `result` and `moved`. Spacelift returns no resource type, read it from the address, for example `aws_s3_bucket` in `aws_s3_bucket.logs`. The full plan JSON cannot be downloaded through the API. To get it, add an `after_plan` hook to the stack that exports `terraform show -json` somewhere the flow can read.
- `Confirm`: confirms a run, with an optional `note`. The run must be `UNCONFIRMED`, otherwise the task fails without sending anything. A confirmed run cannot be stopped, so the task never retries.
- `Discard`: discards a run that has not started applying, with an optional `note`.
- `Retry`: retries a run that Spacelift reports with `canRetry`, which creates a new run, and returns its `runId`. This is different from a Kestra task retry. It takes `wait`, `pollFrequency`, `maxDuration` and `fetchLogs` and behaves like `stacks.Run`, including cancelling the new run on kill.
- `Logs`: stores the logs of a run in one `.log` file in internal storage, with a `=== PHASE ===` line before each phase, oldest first. `runId` defaults to the latest tracked run of the stack and `phases` to every phase that has logs. Outputs are `uri`, `runId`, `state`, `phases` and `lineCount`. Logs are never copied to the execution logs. A running run returns what is available without waiting. Phases past the Spacelift retention period are skipped with a warning.

### How a run state maps to the task state

`stacks.Run` and `runs.Retry` always return `runId` and `state`. A `FAILED` run fails the task and keeps these outputs, so a flow can still read them. A `CANCELED`, `DISCARDED` or `STOPPED` run ends the task as a warning. Every other state is a success, including `UNCONFIRMED`. Use `allowFailure: true` on the task to keep the flow going after a failed run. If the execution is killed while the task waits for the run, the run is cancelled when queued, discarded when it waits for a confirmation and stopped when in progress. A kill after the wait, during the log fetch, leaves the run alone. The cancel happens in the background and never blocks the kill.

## Triggers

- `Trigger` (`io.kestra.plugin.spacelift.stacks.Trigger`): polls the most recent runs of a `stackId` (`runType` `TRACKED` or `PROPOSED`) and starts one execution per run that is in one of `states`. The default states are the final ones, so it fires once per finished run. Add `UNCONFIRMED` to `states` to fire when a run waits for a decision. `fetchLogs` (default `true`) stores the logs of the run that fired. Outputs: `stackId`, `runId`, `state`, `title`, `branch`, `commit`, `triggeredBy` and `logsUri`.

The trigger keeps the delivered runs and their states in the namespace KV store, so a run fires once per watched state (a run that reaches `UNCONFIRMED` and later `FAILED` fires twice). The first poll only records the runs already in a watched state and fires nothing. When several runs match, one execution starts per poll, oldest first.
