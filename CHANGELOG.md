# Changelog

## [1.0.0] - 2026-12-16

First public release: a Kotlin port of AB Assignment for Unity, with behaviour parity with ab-assignment-unity 2.4.0
(the changes since Unity 2.3.0 are listed below). Same Firebase parameter, bucketing, decision rules, events
(byte-identical payloads and request bodies), delivery, retries, host fallback, custom domain rules and storage keys.
Checked against golden vectors generated from the Unity C# code at commit 816b846 (ab-assignment-unity PR #10, which
includes PR #8 and PR #9) on the Mono of the Unity editor, and against the iOS parity fixture recorded in the Unity
editor from the same commit (`spec/`).

Install through JitPack: `com.github.meticalabs:ab-assignment-android:1.0.0` (or `com.metica:ab-assignment:1.0.0`
from source). Requires Android 5.0 (API 21) or later.

Every event carries the app version in the top-level `appVersion` field, as in Unity 2.3.0. On Android
it is `PackageInfo.versionName`, read once at session start, the value the Metica Android SDK sends.

Differences that come from the platform:

- The session starts at process start through an androidx.startup initializer (Unity: before the first scene loads).
  Without it, it starts on the first call; calls made before the library has a `Context` are logged and ignored.
- A session lasts as long as the process. A process started in the background (a push, a job) starts a session too;
  it does not tick until the app comes to the foreground, and the 10 s fetch timer starts at the first foreground
  after the session starts, so a player who opens the app later does not get an immediate fetch timeout.
  `fetch_latency_ms` counts from that foreground, or from process start for a result reported before it. A cached process
  reused for the next launch continues the same session. A Unity player starts its session only when the player
  starts.
- androidx.startup's `InitializationProvider` must stay in the merged manifest (`ProcessLifecycleOwner` needs it); only
  the library's initializer entry may be removed.
- `ABAssignment.current` and `ABAssignment.userId` are nullable: they are null where Unity returns null (first read off
  the main thread) and before the library has a `Context`.
- A main-looper tick every 100 ms replaces Unity's per-frame `Update`, and runs only while the app is in the foreground,
  as `Update` does. Pause and resume come from `ProcessLifecycleOwner`, which reports a pause about 0.7 s after the last
  activity pauses and does not count another activity of the same app (for example a full-screen ad) as a pause; Unity
  also sends queued events on focus loss.
- Requests use `HttpURLConnection` with a 20 s connect timeout and a 20 s read timeout (Unity: one 20 s timeout for the
  whole request). Any timeout counts as a stall, as in Unity.
- The debug override and request logging work in debuggable builds (`FLAG_DEBUGGABLE`), Unity's development builds.
- The obsolete `SetEventSink` / `IAssignmentEventSink` API is not ported.
- Error texts that name an exception type use the Java type name and an empty text when the exception has no message
  (for example in the `error` of an `unassigned_error` row).
- Enum arguments cannot hold values outside the enum, so the Unity checks for such values have no equivalent.
- A failed SharedPreferences write (`commit()` returns false) is logged as an error; the next write tries again and the
  session keeps the values in memory. Unity's `PlayerPrefs.Save` reports no result.

Fixes ported from ab-assignment-unity PR #9 (merged; part of Unity 2.4.0), with the same log texts:

- The library's own assignment and request log lines no longer contain the generated user id, the provider user id, a
  game-supplied id or a request body, in any build. Exception and transport error texts are logged as received. The
  group and client-assignment lines leave the ids out, and the per-request line in debuggable builds shows the host,
  the number of events and their names.
- A Firebase value that arrives after the group is decided and cannot be saved is no longer logged as cached.
- A valid Firebase value decides the session even when caching it throws; the failure is logged as an error. Before,
  the exception left the value unused, so a kill switch received before the group was needed did not apply.
- If reading the stored event queue throws at session start, the session does not write the queue, so the stored
  events are kept for a later session. This session's events are still sent but not stored.
- `custom_user_ids` never cuts an id: pairs that do not fit in 200 characters are left out whole, with one error per
  source. Before, the value was cut at 200 characters with `...[truncated]`, which could send a partial id.

Keep each device's bucket across a percentage change (ramp), as in ab-assignment-unity
[PR #8](https://github.com/meticalabs/ab-assignment-unity/pull/8) (Unity 2.4.0):

- The optional `bucketing_experiment_id` field of `metica_assignment` salts the bucket in place of `experiment_id`, so
  a new `experiment_id` with a new percentage keeps every device's bucket and only devices between the old and the new
  share change group. Absent means the salt is `experiment_id`. A value whose field is not a string or does not follow
  the `experiment_id` format is rejected, with the same error texts as Unity.
- `upliftAssignment` carries `bucketing_experiment_id` (string) and `bucket` (long, 0 to 9999) after
  `metica_percentage`, for assigned sessions that are not client-managed.
- Unity 2.3.0 and earlier ignore the field and split every device again under the new `experiment_id`.

Parity follow-ups, as in ab-assignment-unity [PR #10](https://github.com/meticalabs/ab-assignment-unity/pull/10)
(Unity 2.4.0). Android now matches Unity on Mono, the runtime of the Unity editor and of Mono player
builds:

- Custom domains are checked with Mono's URI rules, so unusual hosts and schemes are accepted or rejected as in Unity.
  In a check of 5,257 domains, Unity, Android and iOS accepted and rejected the same ones. For 66 rejected domains the
  error text differs from Unity's (Android and iOS give the same text): 45 get "scheme must be https or http" where
  Unity says "is not a valid host" (for example `file://`, `net.tcp://` or `wss://` with an unusual authority); 14 get
  the reverse; 5 get "is not a valid host" where Unity says "host contains invalid characters"; 2 get "is not a valid
  host" where Unity says "must not contain credentials". None of them is a usable domain. A domain whose labels all have at most 63 characters is not limited to 256 characters;
  that limit applies only to hosts with a longer label. A domain of 65,520 characters or more, counting `https://`, is
  rejected.
- A `metica_percentage` with more than 28 significant digits is rounded as Mono's `decimal.TryParse` rounds it.
- Doubles in stored values and request bodies are written as Mono's `double.ToString("R")` writes them (15 significant
  digits when they read back as the same double, otherwise 17), and stored numbers are read with Mono's parser. For
  example `1e15` is written `1E+15` and `-0.0` is written `0.0`.
- The `experiment_id` format error names `<studio>_<game>-<YYYYMMDD>-<metica_percentage>`.
- A stored event with a number inside a nested object or array, or a number outside the double range, comes only from
  edited or damaged storage. It is dropped at session start with a warning and removed from storage at once, as is an
  unreadable stored event.
- The golden vectors are generated in this repository by `spec/generate.sh`, on the Mono of the Unity editor
  (`spec/GENERATING.md`). Android also replays a copy of the iOS parity fixture.
