# How the golden vectors were generated

The expected values in `golden-vectors/` were produced by running the Unity package's own C# code, not by any port.

- Source: [ab-assignment-unity](https://github.com/meticalabs/ab-assignment-unity) at commit `3350159` (the head of PR #8: the 2.3.0 runtime with the PR #9 fixes and `bucketing_experiment_id`), all files in `Packages/com.abassignment.unity/Runtime/`, compiled unchanged.
- Toolchain: the .NET 8 SDK 8.0.318 (runtime 8.0.21) that ships with the Unity 6000.6.3f1 editor (`Editor/Data/DotNetSdk`), on Linux x86_64.
  The earlier files for PR #8 head `02362ca` were made on macOS arm64 (`Unity.app/Contents/Resources/Scripting/DotNetSdk`); a Linux run of the same generator gives the same bytes.
  Json.NET (Newtonsoft.Json) is the `Runtime/Newtonsoft.Json.dll` of Unity's `com.unity.nuget.newtonsoft-json` 3.2.1 package (Json.NET 13.0.2), which the Unity package depends on.
- `DEVELOPMENT_BUILD` was defined, as in the Unity editor where the package's EditMode tests run, so the debug override and request logging are active.
- The process culture is the invariant culture.
- The few UnityEngine types the runtime references (`Debug`, `PlayerPrefs`, `MonoBehaviour`, `GameObject`, `Application`, `RuntimeInitializeOnLoadMethod`, `UnityWebRequest` and its handlers) were replaced by stubs that throw when called.
  Only `Application.isPlaying` runs, and it returns false, as in edit mode: the generator creates engines through the package's own test hook `ABAssignment.ResetForTests` with an in-memory store, a fake clock and a fake transport, as the package's EditMode tests do.
  Library log lines go to the scenario recorder or are discarded, so `Debug` is never called.
- The generator (a small console program kept outside this repository) calls the internal classes directly (`Bucketing`, `AssignmentConfig`, `CustomDomainValidator`, `EventValidation`, `Json`, `JsonNumber`, `MeticaIngestEventSender.BuildBody/Encode/BackoffMs/IsPermanentFailure`, `AssignmentEngine.EncodeCustomIds`) for the per-function files, and drives the public `ABAssignment` API for `scenarios.json`.
  It writes the files with Json.NET, indented, with non-ASCII characters escaped.
- Its inputs are separate files that hold only inputs (values, steps, descriptions), never an expected value.
  It reads them with the package's own JSON reader, because Json.NET turns an escaped lone surrogate into U+FFFD and some inputs are lone surrogates on purpose.
  It runs every scenario twice and fails if the two results differ.

Checks made on the output:

- The generator was rebuilt for `02362ca` because the one used for `8c213cf` was not available.
  Built against the `8c213cf` runtime, the rebuilt generator reproduces every file of the previous vectors byte for byte.
- For `3350159` the generator was rebuilt again from the earlier one (`8c213cf`, PR #9 fixes) with the 21 `config.json`
  inputs and the two ramp scenarios added. Built against `491dce4` (PR #8 at `02362ca` merged with Unity `main`), it
  reproduces every file generated from `02362ca` byte for byte except the `source` field, so the PR #9 fixes change no
  vector.
- The ten bucket vectors published in the Unity package README are reproduced.
- The custom-domain messages agree with the Unity package's own tests, which run on Unity's Mono (for example a leading dot and an empty label fail URI parsing before the explicit checks).

What changed from `8c213cf` to `02362ca`:

- Every file: the `source` field.
- `config.json`: valid cases also give `bucketing_experiment_id`; 21 new cases for `bucketing_experiment_id` (valid ids, wrong types, invalid formats, a percentage segment that differs from `metica_percentage`, and the order of the checks).
- `scenarios.json`: assigned `upliftAssignment` payloads and request bodies carry `bucketing_experiment_id` and `bucket` after `metica_percentage`; two new scenarios, `ramp_keeps_bucket` and `ramp_moves_only_devices_between_shares`.

What changed from `02362ca` to `3350159`:

- Every file: the `source` field.
- `config.json` and `scenarios.json`: an invalid `bucketing_experiment_id` error names that field
  (`bucketing_experiment_id "..." does not match ...`) instead of wrapping the `experiment_id` text
  (`bucketing_experiment_id is invalid: experiment_id "..." does not match ...`).

Unity runs on Mono or IL2CPP, not .NET 8.
The two runtimes could differ only in inputs no caller produces: double formatting of numbers with more than 15 significant digits, `System.Decimal` rounding past 28 digits, and URI parsing of malformed hosts.
The vectors follow .NET 8 there.

To regenerate after a change in the Unity package: check out the new commit, rebuild the generator against its `Runtime/` folder, write the files into `golden-vectors/`, and review the diff.
Never edit a vector by hand.
