# ADR 0005: Scope IDEA welcome projects to the selected runtime config

Status: Accepted

Date: 2026-11-27

Implementation: Implemented

## Context

The runtime layout in [ADR 0002](0002-organize-intellij-runtime-directories.md) isolates IntelliJ
system/config/log paths. The non-modal IDEA welcome screen creates an on-disk project named
`IdeaHome`, separate from the default project used as a settings template for new projects. Its
base directory is resolved independently: a saved default-project-directory preference wins,
followed by the `idea.project.path` system property, then `~/IdeaProjects`. Fresh build/checkout
configs do not inherit saved preferences, exposing this home-directory fallback despite runtime
isolation. Earlier command/property probes did not exercise welcome-project creation.

Tests normally bypass welcome-screen startup, but calls to the welcome-project APIs can still
create this directory. Unit-test and headless flags do not prevent the helper's filesystem writes.

The selected config directory already expresses isolation by build, checkout, and purpose, as well
as shared development mode and exact directory overrides. Welcome-project storage should follow
those choices while preserving user-selected project locations.

## Decision

For IntelliJ IDEA launches, including test JVMs, default `idea.project.path` to
`<selected config>/projects` before IDEA starts. Use the common VM-options builder for development,
sbt tests, generated IDEA launch and JUnit configurations, and indexing. Use the selected frontend
config for the split-client properties handoff. Include legacy IDEA edition aliases. Keep other
products' defaults unchanged.

Explicit VM options and the platform's saved-preference precedence remain authoritative. Introduce
no public setting or API change. Generating options must not create directories; IntelliJ creates
the project directory when needed.

When isolating a fork with the explicit test-runtime relocation helper, move an inherited generated
welcome-project path with its config. Preserve differing explicit values. As with
[custom properties defaults](0004-isolate-runtime-custom-properties.md), a value identical to the
old generated default is treated as managed because fork options carry strings without provenance.

## Alternatives

- **Keep the platform default:** fresh runtime configs continue creating `~/IdeaProjects/IdeaHome`.
- **Store welcome projects under the system directory:** keeps them within the runtime, but exposes
  project data to cache clearing.
- **Use one plugin-wide projects directory:** shares project storage across otherwise isolated
  configs and disagrees with explicit config-directory overrides.
- **Apply the default only to development launches:** avoids changing test defaults, but leaves
  tests that exercise welcome-project APIs able to create directories under the user home.

## Consequences

Fresh managed development instances create the welcome project at:

```text
~/.ScalaPluginIU/runtime/<product-build>/<checkoutHash>/dev/config/projects/IdeaHome
```

Project storage follows the selected config directory, including shared mode and explicit config
overrides. Keeping it outside the system directory preserves it when IDE caches are cleared; its
lifecycle follows the config directory instead. Existing projects are neither moved nor deleted.
Tests that create a welcome project use the corresponding `tests/config/projects/IdeaHome` path.
Generated IDEA launch and JUnit configurations must be regenerated to adopt the default.

Verify directory creation with the real provider from a pinned IDEA 263 SDK in a fresh JVM with a
temporary user home, covering development and test options. Checking generated properties alone
does not establish where IDEA creates welcome projects. This default does not establish a
filesystem sandbox for plugins or user actions.

Related issue: [SCL-26534](https://youtrack.jetbrains.com/issue/SCL-26534).

Related serialization contract: [ADR 0006](0006-serialize-literal-jvm-arguments-at-launch-boundaries.md).
