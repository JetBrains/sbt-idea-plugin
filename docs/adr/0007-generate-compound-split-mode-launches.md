# ADR 0007: Generate compound split-mode launches

Status: Accepted

Date: 2026-12-02

## Context

The generated split-mode Application launches the host with `splitMode`, which spawns an embedded
client. IDEA debugs the host directly; the client needs a separate debugger attachment to port 7777.
Client-only debugging and debugging both processes should be supported by generated configurations.

## Decision

Evolve `generateRunConfigForSplitMode` to generate backend and frontend Applications and a Compound
starting both. The Compound keeps the existing split-mode configuration name and file. IDEA owns
both debugger launches and selects their debug ports.

### Connection

The backend keeps `com.intellij.idea.Main` and uses `serverMode` instead of spawning a client. It
listens on loopback with no join token, on a configurable `splitModePort` (5990 by default).

The frontend connects with the packaged client's `tcp-direct://` handler, with SDK/product and
bundled JBR build metadata in the link. The `debug://` handler used by IDEA's dev-build
configurations is gated to source/dev builds and rejects a packaged SDK launch. The direct
connection accepts the local host's certificate without a precomputed fingerprint, which is why
the backend is constrained to loopback.

### Embedded fallback

Inspect the SDK's connection module for the `tcp-direct` handler. Older SDKs without it keep the
previous embedded `splitMode` Application and port-7777 attachment workflow, with an informational
message, so updating sbt-idea-plugin does not replace a working launcher with an unsupported link.
For the same reason, keep the embedded launch, with a warning, when the standalone frontend's
metadata can't be resolved (for example, an unmapped platform or a missing connection module JAR).
The embedded launch needs only the bundled JBR and client properties.

### Frontend launch

Use the SDK's `IntellijLoader` entry point. It selects the frontend product's modular loading
strategy before delegating to `com.intellij.idea.Main`; calling `Main` directly with the backend
classpath would keep the backend product's strategy. Prefer the SDK's `thinClient` command in
`product-info.json` for the entry point, bootstrap JARs, VM-options file and additional JVM
arguments, resolved alongside the existing product launch data. Canonical command metadata keeps
its declared runtime repository and product identity.

SDKs may omit this command. For those, follow Gradle's frontend fallback ([JetBrainsClientArgumentProvider](https://github.com/JetBrains/intellij-platform-gradle-plugin/blob/81a57ddc2d2df6c9fdd987d9bfb1e8eaf9e1f63a/src/main/kotlin/org/jetbrains/intellij/platform/gradle/argumentProviders/JetBrainsClientArgumentProvider.kt#L37-L84)):

- Use `platform-loader.jar` as the sole bootstrap JAR. `IntellijLoader` computes the remaining
  classpath; do not duplicate runtime dependency traversal in sbt-idea-plugin.
- Find the frontend product root and connection module with the existing `ModuleDescriptor`
  parser. Do not load SDK classes in sbt's JVM, which may use an older JDK than the SDK.
- Prefer the compact `module-descriptors.dat` as the runtime repository when present: newer SDKs
  keep required plugin headers there.
- Prefer `bin/jetbrains_client.vmoptions` over the host's VM options file.
- Add the client defaults the command would declare: full-IDE product code, no platform update,
  no settings import prompt, no splash, application info from resources. Apply them after the
  builder's host defaults, which they replace, and before consumer VM options, which may override
  them.

In both cases, omit the host's multi-routing file system (`-Xbootclasspath/a:` and its
`DefaultFileSystemProvider`) from the frontend, matching Gradle. Keep
`-Dkotlinx.coroutines.debug=off`: Gradle removes it from both processes together with its
coroutines debug agent, which sbt-idea-plugin does not add.

### Shared settings and environment

Both Applications keep the plugin artifact build, bundled JBR, user VM options and environment.

- Default `CWM_NO_TIMEOUTS` to `1` for both, as in IDEA's dev-build configurations, so pausing one
  debugger does not disconnect the other process. Explicit environment values override it.
- Default the backend's `IDEA_RESTART_VIA_EXIT_CODE` to `88`, as Gradle does
  ([fix](https://github.com/JetBrains/intellij-platform-gradle-plugin/commit/fdf64f3710bd7b47d2f49ffc4a53dc285116e57a)). A restart request (observed by
  Gradle on the first client join) otherwise relaunches through the SDK's native launcher, which
  drops the Application's VM options and debugger. An Application cannot relaunch itself as
  Gradle's task does, so the backend exits and the user reruns it.

### Frontend runtime and plugins

The frontend uses the selected client runtime paths and its own selector/properties defaults, read
from `idea_client.properties`, which it now references directly. Do not use the platform's
per-process frontend path customizer: the plugin already selects separate client directories,
including exact user overrides.

Its writable plugin directory is `<client config>/plugins`, separate from the backend's SDK-scoped
`custom-plugins` directory. Load the development artifact and declared external `intellijPlugins`
dependencies, including transitive ones, through `plugin.path`; leave bundled plugin discovery to
the SDK. Do not scan the backend's plugin directory for unrelated interactively installed plugins.

Check the port and bundled JBR before writing split outputs, and report their absence as a
warning, preserving the existing behavior for failed generation.

## Alternatives

- Keep `splitMode` and generate a remote attach configuration: still delegates client lifecycle
  and debugger startup to the host, making independent debugging less convenient.
- Use `DevMainKt` for both processes: requires source-build infrastructure outside the consumer SDK.
- Copy frontend classpaths from an IDEA source configuration: mixes product layouts and becomes
  stale when SDK packaging changes.

## Consequences

- Consumers must regenerate configurations. The former split-mode Application becomes a Compound;
  on supported SDKs its program and VM settings move to the backend/frontend Applications.
- Client/host communication uses one explicit port, which must differ for concurrent sessions.
- Both Applications can run independently, so both have a plugin artifact build step.
- The standalone frontend requires a supported product root in the SDK's runtime repository;
  otherwise the embedded launch remains.
- SDKs without canonical frontend metadata still need a small compatibility fallback for
  product-root names and standalone-connection support. Dependency-graph and namespace parsing
  remain the responsibility of existing SDK/platform infrastructure.

Related issue: [SCL-26601](https://youtrack.jetbrains.com/issue/SCL-26601).
