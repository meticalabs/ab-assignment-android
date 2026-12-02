# How the golden vectors were generated

The expected values in `golden-vectors/` were produced by running the Unity package's own C# code, not by any port.

- Source: [ab-assignment-unity](https://github.com/meticalabs/ab-assignment-unity) at commit `d3d17a3` (the 2.2.1
  runtime plus documentation-only commits), all files in `Packages/com.abassignment.unity/Runtime/`, compiled unchanged.
- Toolchain: .NET 8 SDK 8.0.428 on Linux x64, with Json.NET (Newtonsoft.Json) 13.0.2, the version in Unity's
  `com.unity.nuget.newtonsoft-json` 3.2.1 package that the Unity package depends on.
- `DEVELOPMENT_BUILD` was defined, as in the Unity editor where the package's EditMode tests run, so the debug
  override and request logging are active.
- The few UnityEngine types the runtime references (`Debug`, `PlayerPrefs`, `MonoBehaviour`, `GameObject`,
  `Application`, `RuntimeInitializeOnLoadMethod`, `UnityWebRequest` and its handlers) were replaced by empty stubs. None
  of them run: the generator creates engines through the package's own test hook `ABAssignment.ResetForTests` with an
  in-memory store, a fake clock and a fake transport, as the package's EditMode tests do.
- The generator (a small console program kept outside this repository) calls the internal classes directly
  (`Bucketing`, `AssignmentConfig`, `CustomDomainValidator`, `EventValidation`, `Json`, `JsonNumber`,
  `MeticaIngestEventSender.BuildBody/Encode/BackoffMs/IsPermanentFailure`, `AssignmentEngine.EncodeCustomIds`) for the
  per-function files, and drives the public `ABAssignment` API for `scenarios.json`. It writes the files with Json.NET,
  indented, with non-ASCII characters escaped.

Checks made on the output:

- The ten bucket vectors published in the Unity package README are reproduced.
- The custom-domain messages agree with the Unity package's own tests, which run on Unity's Mono (for example a
  leading dot and an empty label fail URI parsing before the explicit checks).

Unity runs on Mono or IL2CPP, not .NET 8. The two runtimes could differ only in inputs no caller produces: double
formatting of numbers with more than 15 significant digits, `System.Decimal` rounding past 28 digits, and URI parsing of
malformed hosts. The vectors follow .NET 8 there.

To regenerate after a change in the Unity package: check out the new commit, rebuild the generator against its
`Runtime/` folder, write the files into `golden-vectors/`, and review the diff. Never edit a vector by hand.
