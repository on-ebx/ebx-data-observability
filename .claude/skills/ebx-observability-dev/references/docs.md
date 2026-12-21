# Documentation

A change is done when every place that describes it says the same thing, in the same words.

## Where

| Document | Update when |
|---|---|
| `README.md` | Always: the feature section, the settings table, "Endpoints", "Start, stop, restart", "Project layout", the SOC 2 table when a control changes |
| `docs/release-notes.md` | Always: one line under the next version, in **New**, **Improved** or **Fixed** (and **Upgrading** when an administrator must do or know something), with a link to the README section |
| `src/main/dist/README.md` | The release package, its scripts, requirements or the short release list change |
| `src/main/resources/static/js/README.md` | A page module is added or its purpose changes |
| `src/main/resources/setup/ebx-data-observability.template.properties` | A setting is added or its meaning or default changes |
| `docs/EBX Observability - User Guide.docx` | Something people see or do on the screens changes |
| `docs/EBX Observability - User Guide.pdf` | Each time the Word guide changes: regenerate it |
| The online user guide | Same as the Word guide; the project owner keeps its link |
| `AGENTS.md` and this skill | A convention changes or a new kind of mistake was found |

## The user guide

- Edit the Word file in its own template: same styles, numbered lists, tables and captions; add a paragraph by copying
  the style of a neighbouring one; never paste formatted text from elsewhere.
- Regenerate the PDF next to it: `soffice --headless --convert-to pdf --outdir docs "docs/EBX Observability - User Guide.docx"`.
- Check the table of contents: each entry's page number must match the page where the heading appears in the PDF
  (`pdftotext -layout`); fix the numbers in the Word file when pages move. Keep the guide short on purpose: say what
  people do, not how it works inside.
- The online guide gets the same paragraph in the same place.

## Release notes

- In `docs/release-notes.md`, one line per change, starting with a bold label: `- **Faster charts:** …`. Say what
  changes for the person, with the setting or screen, and numbers when they matter ("71 KB instead of 86 KB"); end
  with `See [Section](../README.md#section).` when the README explains more.
- The version is the one in `pom.xml`; notes go under `## <version>` until it is released. The short list in
  `src/main/dist/README.md` gets the same change in fewer words.

## Writing style

- **ON EBX**, never "TIBCO". No customer or company names (in code, tests, examples or docs). No timelines or dates of
  plans. Examples use neutral names (`prod`, `ft`, `company.com`, `192.168.1.5` for a network address).
- Short, plain sentences in the active voice; say what something does for the person, then how.
- Same words everywhere: "dashboard", "environment", "settings file", "Known issues", "What needs attention",
  "Alerts and Notifications", "Configuration → Server and storage" (arrow between screen names, bold for buttons and
  screen names in docs).
- Settings in backticks with their full name (`obs.alerts.warning.digest`); defaults in the text where useful.
