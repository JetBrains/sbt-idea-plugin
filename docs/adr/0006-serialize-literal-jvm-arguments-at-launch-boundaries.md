# ADR 0006: Serialize literal JVM arguments at launch boundaries

Status: Accepted

Date: 2026-11-30

## Context

Direct process launches, IntelliJ run-configuration parameter text embedded in XML, and Java argument
files use different representations. Quoting only directory properties confuses literal data with
grouping syntax and loses quotes in arbitrary properties. XML encoding is another independent layer.
The runtime defaults in [ADR 0004](0004-isolate-runtime-custom-properties.md) and welcome-project policy in
[ADR 0005](0005-scope-idea-welcome-projects-to-runtime-config.md) depend on preserving these values.

## Decision

Every public `extraOptions: Seq[String]` entry is one literal JVM argument. Spaces, quotes and
backslashes are data. SDK `.vmoptions` files retain the native one-argument-per-line format, with
blank/comment lines ignored and surrounding line whitespace trimmed; quotes are preserved.
Product-info array entries are also individual literal arguments. No format detection is performed.

Internally, `ParsedJvmArgument` contains one exact argv element. `UnparsedJvmArgument` contains one
serialized element tagged explicitly as IntelliJ run-configuration parameter syntax or Java
argument-file syntax. Use explicit factories and conversions, with no implicit conversions or typed
public entry points. The canonical builder constructs parsed arguments without filesystem writes or
output escaping.

`JvmArgumentSerializationFormat` identifies only the argument formats emitted for launchers.
Input files are decoded by their existing source readers before wrapping literal argument values;
the [input-source reference](../jvm-arguments.md#input-sources-and-decoding) documents those formats
and reader entry points separately.

Pass literal arguments to sbt and process APIs. Serialize complete arguments for IDEA using
`ParametersListUtil`-compatible syntax, then XML-encode attributes exactly once. Preserve tabs and
line breaks with character references and reject unsupported XML 1.0 characters. Encode Java
argument files independently using the Java launcher's escaping rules, including control whitespace.
Keep JUnit's empty-classpath override and split-client Java-properties format.

The [argument-format comparison](../jvm-arguments.md#output-serialization-formats) lists the consumers, grammar
differences and serializer conventions, with the same literal values encoded for both formats.

Keep property values literal. Opt into `unquotedValue` only for directory properties whose IntelliJ
consumer removes surrounding quotes; convert to `Path` in directory-aware callers. Preserve argument
order, duplicate-property precedence, managed-directory precedence, explicit overrides and relocation.
Public builder signatures remain compatibility adapters for their documented output formats.

## Alternatives

- **Treat custom strings as command-line fragments:** ambiguous for spaces, quotes and backslashes;
  impossible to distinguish intended literal data from manually added grouping syntax.
- **Use one escaping function for every output:** IDEA and Java argument files have different grammars;
  XML and Java properties require separate handling too.
- **Add public typed settings:** unnecessary API expansion; the literal-string contract suffices.
- **Work around older sbt argument-file bugs in production:** risks double escaping and inconsistent
  behavior when sbt chooses a direct launch. Require an upstream-fixed version for that path instead.

## Consequences

Users must remove manually added grouping quotes unless those quotes are intended as literal data,
then regenerate IDEA configurations. Scala source escaping still applies. Existing saved directory
preferences and files are preserved; the runtime-layout decisions do not change.

The sbt automatic argument-file writer has an independent literal-double-quote bug, fixed in
[sbt commit 808f601](https://github.com/sbt/sbt/commit/808f601cbcc785bf793d3d6ffcf88d584822b3fb).
The [compatibility audit](../jvm-arguments.md#sbt-argument-file-compatibility) records every stable
release from 1.10.0 through 1.13.1 checked on 2026-11-30. Recommend sbt 1.12.5 or later, preferably
the latest stable sbt 1.x. Ordinary spaces alone are not this failure. Upgrading sbt does not replace
the plugin's IDEA/XML/Java serialization fixes.

Headless probes use the pinned IDEA SDK parser and bundled JBR, actual JVM property observations,
production launch preparation, and fresh consumer sbt processes. Long-argument probes explicitly
exercise the upstream boundary at 1.12.4, 1.12.5 and 1.13.1.
