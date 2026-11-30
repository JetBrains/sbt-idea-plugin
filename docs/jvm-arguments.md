# JVM arguments and launch serialization

This is the detailed reference for JVM argument values, their internal representations, and the
formats used to launch IntelliJ Platform processes. The [README](../README.md#jvm-argument-formats)
provides a short usage guide. [ADR 0006](adr/0006-serialize-literal-jvm-arguments-at-launch-boundaries.md)
records the reasons for these contracts and the alternatives considered.

## Input sources and decoding

Input files and build settings supply literal argument values. Each source has its own reader or
construction logic; `JvmArgumentSerializationFormat` describes only the output formats written
later for launchers. It does not enumerate every input format or retain an argument's origin.

| Source | Input representation | Reader or construction entry point |
| --- | --- | --- |
| SDK `.vmoptions` file | One argument per nonblank, noncomment line; quotes and internal spaces are literal | [`ProductInfoExtraDataProviderImpl.readSdkVmOptionsFile`](../ideaSupport/src/main/scala/org/jetbrains/sbtidea/productInfo/ProductInfoExtraDataProvider.scala), called by `vmOptionsAll` |
| `product-info.json` → `additionalJvmArguments` | JSON array of strings; JSON escapes are decoded, then each string is one argument | [`ProductInfoParser.parse`](../ideaSupport/src/main/scala/org/jetbrains/sbtidea/productInfo/ProductInfoParser.scala), then `ProductInfoExtraDataProviderImpl.vmOptionsAll` |
| `customIntellijVMOptions`, including `Test / customIntellijVMOptions` | `extraOptions` is a sequence of literal strings; heap and debug settings construct individual arguments | [`IntellijVMOptionsBuilder.buildOptions`](../ideaSupport/src/main/scala/org/jetbrains/sbtidea/runIdea/IntellijVMOptionsBuilder.scala) |
| Additional run configurations' `extraVmOptions` | Sequence of literal argument strings, appended to the development options | [`IdeaConfigBuilder.build`](../ideaSupport/src/main/scala/org/jetbrains/sbtidea/tasks/IdeaConfigBuilder.scala), through `CustomIntellijVMOptions.withExtraOptions` |
| Generated defaults and managed runtime directories | Individual arguments constructed from settings and paths | `IntellijVMOptionsBuilder.buildOptions` and `buildArguments` |
| Additional sbt `Test / javaOptions` | Individual argument strings passed to sbt's test fork | sbt's settings/fork machinery; [`Init.projectSettings`](../ideaSupport/src/main/scala/org/jetbrains/sbtidea/Init.scala) appends the plugin-built options |

### SDK file decoding

`ProductInfoParser.parse` reads the JSON document and decodes it into `ProductInfo` and `Launch`
values using Spray JSON. The selected OS/architecture launch record identifies the bundled
`.vmoptions` file through `vmOptionsFilePath`, relative to the SDK root. `readSdkVmOptionsFile` reads
that file as UTF-8, trims each line, and ignores empty lines and lines beginning with `#` after trimming.
It does not split a line at spaces, remove quotes, or interpret argument-file escapes or inline comments.

JSON decoding is a separate step from interpreting JVM arguments. These two source representations
produce the same literal argument, `-Dmessage="hello world"`, including the double quotes:

| Source representation | Example |
| --- | --- |
| One `.vmoptions` line | `-Dmessage="hello world"` |
| One JSON string in `additionalJvmArguments` | `"-Dmessage=\"hello world\""` |

`vmOptionsAll` appends the decoded JSON arguments after the file arguments. It then substitutes
`%IDE_HOME%`, `$IDE_HOME` and `$APP_PACKAGE` with installation paths in both sources. Those literal
strings are wrapped as `ParsedJvmArgument` by the common builder. Source decoding, variable
substitution and launcher serialization are distinct steps.

The plugin reads the selected SDK's bundled file; it does not automatically import the personal
**Edit Custom VM Options** file of the IDE hosting the build. Use the build settings above to
customize the launched development or test JVM.

## Literal inputs and Scala escaping

Every public `extraOptions: Seq[String]` entry is **one literal JVM argument**. This includes
`CustomIntellijVMOptions.extraOptions`, `withExtraOption`, `withExtraOptions`, and
`AdditionalRunConfigData.extraVmOptions`. Spaces, quotes and backslashes belong to the argument's
contents. The plugin knows the boundaries from the sequence entries and does not split them as
command-line text.

Scala string escaping determines which characters enter that sequence:

| Scala source expression | Literal argument contents | JVM property value |
| --- | --- | --- |
| `"-Dmessage=hello world"` | `-Dmessage=hello world` | `hello world` |
| `"-Dmessage=\"hello world\""` | `-Dmessage="hello world"` | `"hello world"`, including the quotes |
| `"-Dlocation=C:\\work\\plugin"` | `-Dlocation=C:\work\plugin` | `C:\work\plugin` |
| `"-Dmessage="` | `-Dmessage=` | Empty string |
| `"-Dmessage=a=b=c"` | `-Dmessage=a=b=c` | `a=b=c` |

The same contract applies to arbitrary JVM arguments and property names, including names with
spaces. Sequence conversions preserve argument order and duplicates; repeated `-D` properties
retain the JVM's last-value-wins behavior. Managed runtime-directory selection follows its existing
[directory override policy](../README.md#directory-overrides-and-shared-development-mode).

File-backed inputs use the [source-specific decoding rules above](#input-sources-and-decoding).
Launcher grouping and escaping are added only when writing the selected output format.

## Argument representations

The internal types in `org.jetbrains.sbtidea.jvmargs` separate logical contents from launcher text:

| Type | Meaning | Example contents, without Scala escaping |
| --- | --- | --- |
| `ParsedJvmArgument` | One exact argument with known boundaries; quotes and whitespace are data | `-Dmessage=hello world` |
| `UnparsedJvmArgument` | One argument already serialized for an explicitly tagged launcher grammar | `"-Dmessage=hello world"`, tagged as IntelliJ run-configuration parameter text |
| `JvmArgumentSerializationFormat` | Identifies a supported output grammar for serialized argument text | `IntellijRunConfiguration` or `JavaArgumentFile` |

“Parsed” describes known argument boundaries. An argument can be wrapped directly from literal
input with `literal` or `literals`; those factories do not remove quotes or interpret escapes.
`values` unwraps parsed arguments at APIs that accept `Seq[String]`.

“Unparsed” describes the receiving launcher's perspective: the text already contains that launcher's
syntax and still awaits interpretation. Its explicit format is never guessed from the text.

```mermaid
flowchart TD
  sdk["SDK .vmoptions"] -->|Read lines and substitute variables| input["Literal argument values"]
  json["product-info.json"] -->|Decode JSON strings and substitute variables| input
  settings["Build settings and generated defaults"] --> input
  input -->|Explicit wrapping| parsed["ParsedJvmArgument"]
  parsed -->|Unwrap for process or sbt APIs| argv["Literal argument sequence"]
  parsed -->|Format-specific serialization| unparsed["UnparsedJvmArgument"]
  unparsed -->|"textFor(expectedFormat)"| text["Serialized String"]
  text -->|Receiving launcher's parser| argument["Original argument contents"]
```

`UnparsedJvmArgument.textFor` checks that the stored format matches the requested format, then
returns the existing serialized text unchanged. It performs no serialization, parsing or syntax
validation. A format mismatch throws `IllegalArgumentException`. The `intellijRunConfiguration` and
`javaArgumentFile` factories tag supplied text; `JvmArgumentSerialization` performs the actual encoding.
The stored `serializationFormat` identifies that output grammar, not the format of an earlier input file.

For example, `textFor(IntellijRunConfiguration)` returns stored run-configuration text
`"-Dmessage=hello world"` unchanged. IDEA's parser subsequently interprets its grouping quotes and
recovers `-Dmessage=hello world`. Encoding the stored text again would escape it twice.

The canonical VM-options builder produces parsed arguments without output escaping or filesystem
writes. `IntellijRuntimeProperties.value` inspects literal property values. Directory-aware callers
can explicitly request `unquotedValue` where the corresponding IntelliJ consumer removes a
surrounding pair of double quotes, then convert the result to `Path` themselves.

## Output serialization formats

`JvmArgumentSerializationFormat` contains the two argument formats the plugin writes for launchers.
Their parsers run in the receiving IntelliJ or Java launcher. The SDK file readers described above
do not use this ADT. Adding input-only cases would imply output support that the serializers do not
provide. XML and Java properties have their own encoding layers, described separately below.

The launch boundaries use these representations:

| Launch boundary | Representation and consumer |
| --- | --- |
| `runIDE` and indexing | Literal argument sequence passed to the process API |
| sbt test options | Literal argument sequence passed to sbt; sbt owns any automatic argument file |
| Generated Application, additional and split-backend configurations | IntelliJ run-configuration parameter text in XML `VM_PARAMETERS`, parsed by `ParametersListUtil` after XML decoding |
| Generated JUnit template | IntelliJ run-configuration parameter text containing the `@argfile` reference, followed by Java parsing the referenced file |
| `junit_template_argfile.txt` | Java argument-file tokens, parsed by the Java launcher |
| Split-client `.properties` | Java-properties values; independent of both JVM argument grammars |

### IntelliJ run-configuration files

Here, **IntelliJ run-configuration parameter text** is the syntax of a run configuration's **VM options**
field. In the generated XML, that field is stored in the `value` attribute of an
`<option name="VM_PARAMETERS">` element. `ParametersListUtil` is IntelliJ's parser for that text;
it does not parse the XML file.

`createIDEARunConfiguration` writes the following files under `.idea/runConfigurations/` at the
build root, according to the enabled generation options:

| XML file | Configuration |
| --- | --- |
| `<project-name>.xml` | Default Application configuration for the development IDE |
| `<project-name><suffix>.xml` | Additional Application configuration with its extra VM options |
| `<project-name> (split mode).xml` | Application configuration for the split-mode backend |
| `_template__of_JUnit.xml` | JUnit template used when IDEA creates new test configurations |

All four use the same `VM_PARAMETERS` field syntax. For example, an XML fragment for one argument
with a space is:

```xml
<option name="VM_PARAMETERS" value="&quot;-Dmessage=hello world&quot;" />
```

The XML parser first decodes the attribute to `"-Dmessage=hello world"`. IDEA's parameter parser
then removes the grouping quotes and supplies the single argument `-Dmessage=hello world` to the
JVM, whose `message` property is `hello world`. The [XML encoding section](#xml-and-java-properties-encoding)
describes the outer escaping layer, including XML metacharacters and control whitespace.

The JUnit template's `VM_PARAMETERS` instead holds the empty-classpath override (`-cp ""`) and an
`@<absolute-path>` argument pointing to `junit_template_argfile.txt` in the same directory. IDEA
parses that reference as one argument; the Java launcher then reads the companion file using
**Java argument-file syntax**. The companion file contains the test classpath and VM options.
Classpath operands and the complete `@argfile` reference are each individual arguments.

IDE/SDK `.vmoptions` files configure the IDE process itself and use the separate one-argument-per-line
input convention described [above](#input-sources-and-decoding). They do not store the
space-separated VM options field from a project run configuration.

### Authoritative references

IDEA's run configuration **VM options field** and the SDK's **`.vmoptions` file** are different
representations. Their owners document the formats separately:

| Representation | Official documentation | What it documents |
| --- | --- | --- |
| IntelliJ run-configuration parameter text | [JetBrains: Application configuration, VM options](https://www.jetbrains.com/help/idea/run-debug-configuration-java-application.html#vm-options) | Space-separated options, double-quote grouping and escaped literal double quotes |
| IDE/SDK `.vmoptions` file | [JetBrains: Advanced configuration, common JVM options](https://www.jetbrains.com/help/idea/tuning-the-ide.html#common-jvm-options) | One option per line, with an example file |
| Java `@argfile` tokens | [Oracle: Java 17 launcher, command-line argument files](https://docs.oracle.com/en/java/javase/17/docs/specs/man/java.html#java-command-line-argument-files) | Argument-file syntax, including whitespace, quotes, backslashes, control escapes, comments and line continuation |

For exact IDEA compatibility, JetBrains also publishes `ParametersListUtil`'s
[documented join/parse conversions](https://github.com/JetBrains/intellij-community/blob/cd88d4415b29b4b918e47db755abfc7eac8b6239/platform/util/src/com/intellij/util/execution/ParametersListUtil.java#L29-L99)
and [parser/escaper implementation](https://github.com/JetBrains/intellij-community/blob/cd88d4415b29b4b918e47db755abfc7eac8b6239/platform/util/src/com/intellij/util/execution/ParametersListUtil.java#L100-L195).
These source links use a fixed revision so the reference remains stable. The implementation covers
details beyond the help page, including empty arguments, parser flags and trailing backslashes;
the SDK probes verify behavior against the actual selected IDEA parser.

### Grammar differences and serializer conventions

The following describes the plugin's output. Choices such as always quoting Java tokens are
serializer conventions, rather than restrictions imposed by the grammar.

| Aspect | IntelliJ run-configuration parameter text | Java argument-file text |
| --- | --- | --- |
| Layout | Tokens joined with spaces | One token per line; both grammars support whitespace-separated tokens |
| Grouping | Quote empty arguments and arguments containing whitespace or `\|` | Always quote each complete argument; the grammar also accepts unquoted tokens |
| Literal double quotes | Escape as `\"` | Escape as `\"` inside the quoted token |
| Ordinary backslashes | Preserve them | Double every literal backslash inside the quoted token |
| Trailing backslashes | Move outside the closing grouping quote so they cannot escape it | Keep inside the quotes as escaped backslash pairs |
| Control whitespace | Preserve actual characters inside grouping quotes | Encode tab, line feed, carriage return and form feed as `\t`, `\n`, `\r` and `\f` |

These examples show literal contents and serializer output, without Scala string or XML escaping:

| Literal argument | IntelliJ run-configuration parameter text | Java argument-file token |
| --- | --- | --- |
| `-Dflag=true` | `-Dflag=true` | `"-Dflag=true"` |
| `-Dmessage=hello world` | `"-Dmessage=hello world"` | `"-Dmessage=hello world"` |
| `-Dmessage="hello world"` | `"-Dmessage=\"hello world\""` | `"-Dmessage=\"hello world\""` |
| `-Dpath=C:\with space\` | `"-Dpath=C:\with space"\` | `"-Dpath=C:\\with space\\"` |
| Empty argument | `""` | `""` |
| `-Dmessage=` | `-Dmessage=` | `"-Dmessage="` |
| `-Dmessage=a=b=c` | `-Dmessage=a=b=c` | `"-Dmessage=a=b=c"` |
| `-Dmessage=Ω & < >` | `"-Dmessage=Ω & < >"` | `"-Dmessage=Ω & < >"` |

For an actual tab in an argument, IDEA text contains that tab inside grouping quotes. The Java
argument-file token contains the two characters `\t`, which Java decodes back to a tab. Some tokens
encode identically in both formats, but the formats are not interchangeable.

## XML and Java-properties encoding

XML attribute encoding is an independent outer layer, applied once after assembling IntelliJ
run-configuration parameter text. For example:

```text
Literal argument:       -Dmessage=hello & world
Run-configuration text: "-Dmessage=hello & world"
XML attribute:          value="&quot;-Dmessage=hello &amp; world&quot;"
```

After XML decoding, IDEA receives the parameter text shown on the second line. Its parameter parser
then recovers the first line. A literal value containing `&quot;` remains those six characters after
the XML round trip; it is not interpreted as an extra quoting instruction.

Tabs, line feeds and carriage returns use `&#9;`, `&#10;` and `&#13;` character references so XML
attribute normalization preserves them. Unsupported XML 1.0 characters, including form feeds and
unpaired surrogates, are rejected with an error identifying the character. The Java argument-file
serializer can encode form feeds because that text does not pass through XML.

Generated JBR and environment path attributes receive XML attribute encoding directly. They are
attribute values, rather than JVM argument sequences.

Split-client properties use Java-properties encoding. For example, the literal property value
`C:\work\config` is stored as `C:\\work\\config` by the properties writer and recovered by a properties
reader. JVM grouping quotes are not added to these values. Scala source escaping, launcher syntax,
XML attributes and Java properties are distinct layers; encode only for the layer being written.

## sbt argument-file compatibility

Use **sbt 1.12.5 or later**, preferably the latest stable sbt 1.x. Older versions have a separate
literal-double-quote bug when sbt chooses its automatic argument-file path, for example for long
commands. Ordinary spaces alone are handled correctly and are not the same failure.

Source audit checked on **2026-11-30**: every published stable sbt 1.x release from 1.10.0 through
1.13.1, comparing the tagged `run/src/main/scala/sbt/Fork.scala` argument-file writers against
[Maven Central's published versions](https://repo.maven.apache.org/maven2/org/scala-sbt/sbt/maven-metadata.xml).

| Published versions | Literal-double-quote bug in sbt's automatic argument files |
| --- | --- |
| 1.10.0–1.10.11 | Affected |
| 1.11.0–1.11.7 | Affected |
| 1.12.0–1.12.4 | Affected |
| 1.12.5–1.12.15 | Fixed |
| 1.13.0–1.13.1 | Fixed |

The [upstream fix](https://github.com/sbt/sbt/commit/808f601cbcc785bf793d3d6ffcf88d584822b3fb)
adds escaping for literal double quotes to the existing backslash escaping. Consumer probes force
long commands on 1.12.4, 1.12.5 and 1.13.1 to check that boundary. The plugin adds no workaround for
affected releases. Upgrading resolves this upstream bug; the plugin's independent IntelliJ
run-configuration parameter, XML and Java argument-file serialization fixes remain necessary.

## Migration and verification

Remove manually added grouping quotes unless those quotes are intended as literal data. For an
intended property value of `hello world`, replace the Scala expression `"-Dmessage=\"hello world\""`
with `"-Dmessage=hello world"`. Keep the first expression when the property value should itself
contain the surrounding double quotes. Scala escaping still applies to quotes and backslashes.

Rerun `createIDEARunConfiguration` to regenerate Application and JUnit configurations after updating
the build definition.

The regression probes check the real pinned IDEA SDK parser and its bundled JBR, generated
Application and JUnit launches, production `IdeaRunner` preparation and execution, and fresh
consumer sbt forks. They compare exact arguments and observed JVM values, including literal quotes,
whitespace, backslashes, empty values, additional equals signs, Unicode and XML metacharacters.
They also retain the welcome-project directory checks, runtime relocation and absence of directory
creation while options are constructed.
