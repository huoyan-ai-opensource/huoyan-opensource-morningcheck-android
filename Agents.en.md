# Agent instructions

[简体中文](AGENTS.md) | English

Follow the workspace rules and these repository-specific rules when working on `huoyan-opensource-morningcheck-android`.

## Dialogs and feedback

- Use the project's custom list dialogs for choices and custom AlertDialog style for confirmation and risk notices. Do not use default system confirmation styles.
- Show errors, exceptions, and success through the corresponding `ToastEx` error/success method. Do not display operation results in page, card, or form text, and do not infer the result type from the message text.
- Display request, read, or processing progress only in a Loading dialog. Close it on completion, failure, or page destruction, avoiding leftover overlays and duplicate submissions.
- Do not expose SDK readiness or key diagnostics in normal UI. Display only business states explicitly requested by the user; that exception does not allow extra internal states or operation results.
- Support the application's maximum 130% font size in every page, list, form, navigation element, and dialog. Allow wrapping or content scrolling and keep essential actions reachable.

## Shared interface styles

- Match the sibling retail, receipt and sampling Apps: use the existing light blue and white palette, font family and role based corners. `app/src/main/res/values/mc_corners.xml` is the single source for rectangular corners. Reference existing `dp_*` resources and do not shrink radii in landscape or wide screen overrides.
- Buttons, inputs, search fields, choices, status fields, image frames and Toasts use `mc_corner_control` (base 4); content cards and home tiles use `mc_corner_card` (base 6); non-fullscreen dialog surfaces use `mc_dialog_surface` / `mc_corner_dialog` (base 8). Edge headers, footers and ordinary table rows stay square. Switches and progress tracks remain capsules; circular indicators remain circles.
- Primary, secondary, danger, pressed, selected and disabled states share the same control radius. Image and preview clipping must match the background. Check default, landscape, portrait and wide screen resources together.
- Use the existing `retail_sans` font family, primary `#3F3EED`, page background `#F2F4F8`, body `#293A51`, secondary text `#637187` and soft action background `#EDF0FF`. Preserve business status colors and the maximum 130% application font setting.
- Follow the sibling receipt App's settings and maintenance layouts: page insets 16 horizontally and 8 vertically, card padding 12, card gap 8, labels on the left and values/arrows on the right, and a white footer with insets 16 horizontally and 6 vertically. Use existing dimension resources. Let rows and buttons grow from their minimum height and allow card content to scroll; do not shrink spacing or fonts for landscape.
- Use the receipt App's corresponding sizes, typography and home proportions. Standard application font scale is 1.0, with choices 85%/100%/115%/130% and no extra multiplier. Shared headers use 32, back controls 56 by 24, and the landscape home hero/grid ratio is 28:72. Copy missing common dimensions unchanged for each qualifier into `mc_reference_dimensions.xml`, leaving the original dimension tables and system settings unchanged. Java must not override icon dimensions defined by XML.

## Code style

- Follow adjacent code and the project's existing reformat. Preserve indentation, wrapping, blank lines, and comment style.
- Java uses four spaces, opening braces on declaration lines, annotations on their own lines, and expanded method bodies. Retain existing short guard statements.
- XML uses four spaces, one attribute per line, blank lines between sibling controls, and separate lines for style items. Do not compress layouts or methods into single lines.
- Limit formatting to the affected code; do not reformat unrelated files or overwrite the user's formatting.

## Build and release requirements

- Current source versions are App `2.0.4` (`versionCode=6`) and standalone client JAR `2.1.0`. Maintain them separately; an App release alone does not require a client version increment.
- The App package is `cc.huoyan.opensource.morningcheck`. Do not change the morning-check SDK service package, AIDL contract, or public client JAR API.
- Use JDK 17, Gradle 8.14.3, and Android SDK / Build Tools 35. Java source and target compatibility are 11. On Windows, follow the workspace toolchain rules: select a JDK from `D:/JDK`, set `GRADLE_USER_HOME=D:/Gradle`, and reuse caches first.
- The App consumes the committed client JAR in `app/src/main/libs/`. After changing `huoyanClient` source, explicitly run `:huoyanClient:updateAppSdkJar`; ordinary App builds do not rebuild the JAR.
- Maintain the client version in `morningcheckClientVersion` in the root `build.gradle`. Manage the App version separately. When upgrading the client, update the JAR, guide source filenames, documentation, and compatibility table together.
- Keep the Word source files in `app/src/main/libs/`, named `huoyan-morningcheck-client-<JAR-version>-integration-guide.zh-CN.docx` (Chinese) and `huoyan-morningcheck-client-<JAR-version>-integration-guide.en.docx` (English).
- Include both Word guides in `docs/` inside the delivery ZIP and as separate GitHub Release Assets. Filenames, versions, and contents must match the source files. Stop publication on a missing, empty, or mismatched file; an English guide outside the ZIP alone is insufficient.
- Display the full project filenames in Assets. Do not set custom labels or append `#label` when uploading. Include every attachment except the checksum file itself in `SHA256SUMS`; update checksums and release notes when attachments change.
- GitHub checking and release workflows must use manual `workflow_dispatch` only. Do not enable builds or publication on pushes, pull requests, or tags, and do not restore CNB Release download links.
- Run the full local test and build commands before changing a workflow, then verify the actual outputs after editing. Do not describe a local Windows check as a successful GitHub Ubuntu run or invent repositories, Releases, download links, or validation records.
- Never commit production signing keys or passwords. The only exception is the already-public experimental key `signing/xinhai-debug-demo.jks`, restricted to noncommercial experiments and test Release builds. Configure all four production signing properties in the untracked `local.properties`.
- See [Releasing](docs/releasing.md) (Chinese) for the complete procedure.
