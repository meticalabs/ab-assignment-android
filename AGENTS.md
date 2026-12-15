# AB Assignment for Android: guide for contributors and coding agents

## What this is

A Kotlin port of [AB Assignment for Unity](https://github.com/meticalabs/ab-assignment-unity) (2.3.0 with
`bucketing_experiment_id`, commit 02362ca).
The iOS port ([ab-assignment-ios](https://github.com/meticalabs/ab-assignment-ios)) follows the same behaviour.

## Structure

- `ab-assignment/` the library, package `com.metica.abassignment`, coordinates `com.metica:ab-assignment` (version in
  `gradle/libs.versions.toml`). Public API: `ABAssignment` and the types it uses; everything else is `internal`
  (explicit API mode). `AssignmentEngine.kt` is the core, a line-by-line port of `AssignmentEngine.cs`.
  `DotNet.kt` holds the few .NET behaviours the port must copy (number and date formatting, decimal parsing, whitespace,
  UTF-8 and URI escaping).
- `ab-assignment/src/test/` ports of the Unity EditMode tests (each test says `// Unity: <Class>.<Method>`), the
  golden-vector tests, and Robolectric tests for the Android-only parts.
- `spec/golden-vectors/` JSON test vectors shared with the iOS port, generated from the Unity C# code; see
  `spec/README.md` and `spec/GENERATING.md`.
- `sample/` sample app. Firebase is used only here.

## Commands (JDK 17)

```bash
./gradlew build test lint
./gradlew :ab-assignment:testDebugUnitTest
./gradlew :ab-assignment:publishToMavenLocal
./gradlew :sample:assembleDebug
```

## Rules

- **Parity:** behaviour must match ab-assignment-unity. To change behaviour, change the Unity package (or agree the
  change for all platforms) first, regenerate the golden vectors from the Unity code, then change this port and its
  tests. Never edit a golden vector by hand to make a test pass.
- The library has no runtime dependency on Firebase, AppLovin, the Metica SDK, OkHttp or Ktor.
- Keep the Unity log texts, event names, payload fields and storage keys unchanged.
- Style: official Kotlin style, 4-space indent, braces on every `if`/`else`, no inline `if` expressions, backticked
  test names. `./gradlew lint` must pass.
- No AI or agent attribution anywhere: not in commits, code, comments or docs.
- Do not push, open pull requests or change repository settings without a review by a maintainer.
