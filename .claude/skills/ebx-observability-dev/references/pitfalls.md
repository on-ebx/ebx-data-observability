# Pitfalls already met (do not repeat them)

## Windows and Eclipse (the main development setup)

- **Eclipse warnings count.** Eclipse flags unused imports, unused private fields and methods, a serializable class
  without `serialVersionUID` (anonymous ones too), and `@SuppressWarnings` it finds unnecessary. Leave none.
- **Fully qualified names hide imports.** `java.util.List.of(...)` in code makes `import java.util.List` look unused;
  use the import.
- **The developer may reorganise imports** (Organize Imports). Before writing a file, compare with the working copy and
  merge your change into it.
- **m2e:** plugin executions Eclipse does not need carry `<?m2e ignore?>` in `pom.xml` (enforcer, the Mockito agent
  path). If "Cannot access Key[…MavenProject…] outside of a scoping block" remains, the Eclipse Error Log names the
  plugin; do not guess.
- **Symbolic links** need administrator rights on Windows: tests that make one catch `FileSystemException` /
  `UnsupportedOperationException` and call `Assumptions.abort`.
- **No `/proc`, `/tmp` or Unix paths in test expectations**: pass the folders as parameters and use `@TempDir`.
- **Line endings**: `.cmd`, `.bat`, `.ps1` keep CRLF; `.sh`, `.command` and `.properties` keep LF (`.gitattributes`).
  Edit them without changing their line endings.
- **A running service holds its jar** on Windows: rebuild only after it has stopped. The restart scripts do that (stop,
  `mvn clean install` when `src/` or `pom.xml` changed, start; `OBS_SKIP_TESTS=1` skips the tests). "It still behaves
  the old way" usually means an old jar: restart from the project folder, or run `scripts/build`.
- **Paths moved**: the double-click files and `start-options.properties` are in `launch/`, the user guide PDF and the
  release notes in `docs/`; the dashboard is under `/ebx-observability/` (`obs.server.context-path`). Do not put
  files back at the root (`ProjectLayoutTest`) or write addresses starting with `/` (`StaticPathsTest`).

## Networks and machines

- **Company laptops refuse connections to their own network address** (firewall, endpoint security): Java RMI (JMX)
  hands out the machine's address (`192.168.x.x`), not `localhost`. Product code connects through 127.0.0.1
  (`LoopbackRmiSockets`); tests bind and connect to `127.0.0.1` only.
- **Liberty on IBM Semeru (OpenJ9)** cannot be attached from a HotSpot Java: say so, suggest a JMX port.
- **Same OS user and primary group** are needed for local attach (and a target without
  `-XX:+DisableAttachMechanism`); report why a process could not be read.
- **Proxies**: health checks and scripts never go through `http_proxy` for localhost (`--noproxy`).

## Setup and secrets

- **No master key before the first setup finishes.** Anything that encrypts during the setup (the Test button) uses
  `SecretResolver.protectForCheck`; saved passwords are encrypted at Finish with the real key.
- **An admin password already set** (settings file, environment variable, Java option) means the setup keeps it: say so
  on the screen; never hide fields silently.
- **A password found on this machine never goes to the browser**: the screen says it was found and hidden; Test and
  Save use it on the service.
- **Never read or copy the developer's own `ebx-data-observability.properties`** or print a secret value.

## Messages and alerts

- **False alarms are bugs.** A check that cannot run says "not checked" (information), not a warning; expected long
  tasks are Expected; per-line alerts flood people (alerts are per rule key and file; messages are per problem).
- **Silent failures are bugs**: a script, a check or a screen that fails says what happened and what to do.
- **Words**: "dashboard", not "report"; "ON EBX", never "TIBCO".

## Process

- **Do not commit, push, tag or merge** unless the developer asks; stage and give the commit message. Assistant
  sandboxes may have no Git credentials or SSH access: then the developer pushes from their own machine.
- **Work only on the current feature branch**; if the developer has merged and switched to `main`, start a new branch
  from the latest `main` and carry over only what is not merged yet.
- **Answer questions before changing code.** "Suggest", "why", "is it possible", "will it work" ask for an answer.
