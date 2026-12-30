# CI MCP Server for QuPath 0.7

[QuPath CI catalog and documentation](https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/)

CI MCP Server is the shared local server for CI Analysis and CI Workflow.
Open either extension in a local QuPath project to start it and register that
extension's tools. The shared **Local MCP…** dialog is also available under
**Extensions → CI MCP Server**. Use the command shown there to configure
a client or to pause and resume the server.

The server listens only on loopback. The stdio adapter uses the
authenticated descriptor in the current user's QuPath data folder. The
descriptor rotates when switching projects. The prior CI Analysis adapter
path is retained for existing client registrations. Existing Analysis tool
names are available when CI Analysis is open.

The local skill list includes CI HCS, CI Confluence and CI Drift Correction when
their extensions are installed. Starting with 0.1.5, use `ci_read_skill` with
`qupath-ci-drift-correction` to review the reference channel and axis settings.
The same skill is available as an MCP resource.

Run `./gradlew checkSkills -PqupathAppDir=... -PciExtensions=...` with the
QuPath app library directory and a directory of built CI extension JARs.
The check compares all bundled skill names and contents with the server list.

Install the JAR in the QuPath extensions folder alongside the current
CI Analysis or CI Workflow JAR. To build, use JDK 25 and run
`./gradlew jar`. With a local QuPath installation,
`-PqupathAppDir=C:/path/to/QuPath/app` compiles against its bundled libraries.

### Tracking

ci_list_skills and ci_read_skill include qupath-ci-trackastra when the extension is installed. Use its TRACKASTRA step through the CI Workflow tools.
