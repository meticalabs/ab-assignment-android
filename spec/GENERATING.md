# How the golden vectors are generated

The expected values in `golden-vectors/` are produced by running the Unity package's own C# code, not by any port.
`spec/generate.sh` does it in one step.

## Running it

```sh
UNITY_EDITOR=$HOME/Unity/Hub/Editor/6000.6.3f1/Editor/Unity spec/generate.sh ../ab-assignment-unity
```

- The argument is the root of an [ab-assignment-unity](https://github.com/meticalabs/ab-assignment-unity) checkout.
  The script takes `Packages/com.abassignment.unity/Runtime/` from the checkout's `HEAD` commit (with `git archive`)
  and refuses to run when that folder has uncommitted changes, so the vectors always come from a commit.
- `UNITY_EDITOR` is the Unity editor binary. Without it the script uses the macOS path
  `/Applications/Unity/Hub/Editor/6000.6.3f1/Unity.app/Contents/MacOS/Unity`. On Linux use `Editor/Unity` inside the
  editor folder, as above.
- It writes every file in `golden-vectors/`. Review the diff afterwards. Never edit a vector by hand.
- Its scratch folder `spec/.generator-work/` is deleted at the end and is ignored by git.

## What it does

- Toolchain: the Mono that ships with the Unity editor (`MonoBleedingEdge`), the runtime Unity uses for the package in
  the editor and in Mono player builds. The runtime files and the generator are compiled together with that Mono's
  `csc`, then run with that Mono.
- Json.NET (Newtonsoft.Json) is the `Runtime/Newtonsoft.Json.dll` of Unity's `com.unity.nuget.newtonsoft-json` 3.2.1
  package (Json.NET 13.0.2), which the Unity package depends on. The script starts the editor in batch mode on an
  empty project whose manifest lists only that package, and takes the DLL from the project's package cache.
- `DEVELOPMENT_BUILD` is defined, as in the Unity editor where the package's EditMode tests run, so the debug override
  and request logging are active.
- `Main` sets the process culture to the invariant culture.
- The few UnityEngine types the runtime references (`Debug`, `PlayerPrefs`, `MonoBehaviour`, `GameObject`,
  `Application`, `RuntimeInitializeOnLoadMethod`, `UnityWebRequest` and its handlers) are replaced by stubs in
  `generator/UnityStubs.cs`: `Debug` does nothing, `PlayerPrefs` keeps values in memory, `Application.isPlaying` returns
  false, as in edit mode, and `UnityWebRequest.SendWebRequest` throws. The generator creates engines through the
  package's own test hook `ABAssignment.ResetForTests` with an in-memory store, a fake clock and a fake transport, as
  the package's EditMode tests do. Library log lines go to the
  scenario recorder or are discarded, so `Debug` is never called.
- The generator (`generator/Program.cs` and `generator/Scenarios.cs`) calls the internal classes directly
  (`Bucketing`, `AssignmentConfig`, `CustomDomainValidator`, `EventValidation`, `Json`, `JsonNumber`,
  `MeticaIngestEventSender.BuildBody/Encode/BackoffMs/IsPermanentFailure`, `AssignmentEngine.EncodeCustomIds`) for the
  per-function files, and drives the public `ABAssignment` API for `scenarios.json`. It writes the files with Json.NET,
  indented, with non-ASCII characters escaped.
- The inputs are written in the generator and in `generator/inputs-ramp.json` (the ramp scenarios, the config values
  added for `bucketing_experiment_id`, and the two longest custom domains). They hold only inputs (values, steps,
  descriptions), never an expected value. The generator runs every scenario twice and fails if the two results differ.
- Each file's `source` names the Unity commit, the editor version and the Json.NET version.

The current files come from ab-assignment-unity `816b846` (PR #10, the 2.4.0 runtime) on the Mono of Unity
6000.6.3f1 on Linux x86_64. Running the script again on the same commit gives the same bytes.

## What changed from `3350159` to `816b846`

The earlier files (`3350159`) were made on the .NET 8 SDK that ships with the editor, by a generator kept outside this
repository. The generator is now in `generator/` and runs on the editor's Mono. From `3350159` to `816b846`:

- Every file: the `source` and `generated_by` fields.
- `config.json` and `scenarios.json`: an invalid `experiment_id` or `bucketing_experiment_id` error names the format
  `<studio>_<game>-<YYYYMMDD>-<metica_percentage>` instead of `<game-applovin-id>-<YYYYMMDD>-<metica_percentage>`
  (Unity commit `dda2be1`).
- `json.json` `doubles`: Mono's `double.ToString("R")`, which tries 15 significant digits and uses 17 when those do not
  read back as the same double. So `1e15` is written `1E+15`, `123456789012345.6` is written `123456789012345.59`,
  `5e-324` is written `4.94065645841247E-324`, and `-0` is written `0.0`.
- `json.json` `numbers`: a stored number outside the double range (`1e400`, `-1e400`) has `"type": "out_of_range"`
  and no value (Unity's `JsonNumber.ToLongOrDouble` returns null), and doubles above `long` read back as Mono prints
  them (`9.2233720368547758E+18`).

Other Unity changes in that range (a `\u` escape without four hex digits, a very long custom id, stored events that
cannot be sent) are covered by the Unity and Android tests and the iOS fixture; they change no vector.

## The iOS parity fixture

`ios-parity-fixture.json` is a byte-identical copy of ab-assignment-ios
`Tests/ABAssignmentKitTests/Fixtures/parity-fixture.json`, recorded by running the Unity package inside the Unity
editor. `IosParityFixtureTest.kt` replays it on Android, and checks that its `unity_package_commit` starts with the
commit in the golden vectors' `source`, so both sets come from the same Unity code.

To refresh it, regenerate it in ab-assignment-ios against the same Unity commit as the vectors and copy it here:

```sh
cd ../ab-assignment-ios
UNITY_EDITOR=$HOME/Unity/Hub/Editor/6000.6.3f1/Editor/Unity ParityFixture/generate.sh ../ab-assignment-unity
cp Tests/ABAssignmentKitTests/Fixtures/parity-fixture.json ../ab-assignment-android/spec/ios-parity-fixture.json
```

See ab-assignment-ios `ParityFixture/` for what the fixture holds and how it is recorded.
