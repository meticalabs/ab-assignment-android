# Golden vectors

Test vectors for the Android port of AB Assignment. The expected values come from the Unity package's C#
code (ab-assignment-unity 816b846, PR #10: the 2.4.0 runtime) run on the Mono of the Unity editor by
[`generate.sh`](generate.sh), not from any port; see [GENERATING.md](GENERATING.md). The port is correct when it
reproduces every file. The Android tests that read them are
`ab-assignment/src/test/kotlin/com/metica/abassignment/GoldenVectorTest.kt` and `ScenarioRunner.kt`.

The iOS port does not read these files: it replays its own fixture, recorded in the Unity editor (ab-assignment-ios
`ParityFixture/`). A byte-identical copy of that fixture is [`ios-parity-fixture.json`](ios-parity-fixture.json), and
Android replays it too (`IosParityFixtureTest.kt`). Both come from the same Unity commit.

All files are UTF-8 JSON with non-ASCII characters written as `\uXXXX` escapes, so strings with lone surrogates
survive. Each file has `source` and `generated_by` fields, a `description`, and one or more arrays of cases.

| File | Cases | What it covers |
|---|---|---|
| `bucketing.json` | `cases` | `bucket` and `group` for `experiment_id` (the salt, which is `bucketing_experiment_id` when a value sets one), `user_id`, `metica_percentage_bp`: the published vectors, unicode, empty and control-character ids, a lone surrogate (UTF-8 encoded as `EF BF BD`) and the split boundaries |
| `config.json` | `cases` | a `metica_assignment` value (or null) and either `valid: true` with `experiment_id`, `bucketing_experiment_id` (`experiment_id` when the value has none), `metica_percentage_bp`, `enabled`, or `valid: false` with the exact `error` string. Includes `bucketing_experiment_id` values of the wrong type or format, and the order of the checks. Includes the decimal rounding of `System.Decimal` for numbers with more than 28 digits |
| `custom-domain.json` | `cases`, `resolve` | custom domain input and the normalised `base_url` or the exact `error` message; `resolve` adds null and blank input (production) |
| `event-validation.json` | `validate`, `cap` | event name and payload checks and the 200-character cap. Payload entries are `[key, type, value]` with type `s` string, `b` bool, `i` int, `l` long, `d` double (value as text: `1.5`, `NaN`, `Infinity`), `n` null, `o` empty object, `a` empty array. When a value has an unsupported type, the error names the platform's own type (.NET `Dictionary\`2`); compare only the text before ` has unsupported type ` |
| `json.json` | `parse`, `doubles`, `strings`, `numbers` | the library's own JSON reader and writer (`Json.cs`), which formats stored values: parse results (`write` is the value written back) or exact errors; double and string formatting by the stored-value writer (`json_write`) and by the request body writer, Json.NET (`newtonsoft`); how a stored number reads back (`long`, `double`, or `out_of_range` when it is outside the double range and reads as null) |
| `payloads.json` | `bodies`, `encode`, `custom_user_ids`, `backoff`, `permanent_failure` | byte-exact request bodies for given events (an event's `app_version` null leaves `appVersion` out); query value encoding; the `custom_user_ids` field; retry delays; which HTTP statuses drop a batch |
| `scenarios.json` | `scenarios` | end-to-end runs of the engine (see below) |

## App version

Events carry the app's user-facing version string in a top-level `appVersion` field (left out when unknown). Each port
reads it once at session start from its platform: Unity `Application.version`, Android `PackageInfo.versionName`, iOS
`CFBundleShortVersionString` (not `CFBundleVersion`, the build number). The vectors take the value as an input
(`app_version` in `payloads.json` bodies and in the `new_process` step).

## Bucketing id

A value may set `bucketing_experiment_id` to keep each device's bucket across a percentage change (a ramp). The bucket
is then salted with it instead of `experiment_id`. An assigned `upliftAssignment` carries `bucketing_experiment_id` and
`bucket` (an integer) right after `metica_percentage`; unassigned and client-managed rows have neither. The scenarios
`ramp_keeps_bucket` and `ramp_moves_only_devices_between_shares` cover a ramp, a chained ramp, a ramped value served
from the cache after a relaunch and on a new UTC day, and an invalid `bucketing_experiment_id` reported and cached. The
assignment in `results` has no `bucketing_experiment_id` (the Unity result keeps it internal); the events carry it.

## Scenarios

Each scenario is a list of `steps` run against a fresh in-memory store, a fake clock that starts at
`2026-10-16T10:00:00Z` with a monotonic counter at 0, and a fake transport that answers every request with HTTP 202
until a step changes that. Backoff jitter is 1.0, the debug override is enabled (Unity editor and development builds),
and the main thread is the thread that runs the steps.

| Step | Meaning |
|---|---|
| `seed_store` `key`, `value` | write a raw stored value |
| `new_process` `initialize`, `listen`, `platform`, `app_version` | a new engine over the same store, clock and transport (a cold start) whose app version reads `app_version`; add the recording listener if `listen`; call `Initialize(app_id, api_key)` if `initialize`. `platform` null means events are logged and discarded instead of sent. `app_version` null or empty means the app version is unknown, so `appVersion` is left out of the events |
| `new_processes` `count` | `count` times: `new_process` (initialised, listening, with the last `platform` and `app_version`) and read `Current` |
| `initialize` `app_id`, `api_key`, `custom_domain` | call `Initialize`; result `{"threw":false}` or `{"threw":true,"message":...}` |
| `user_id`, `current`, `try_get_current`, `tag_placement` `placement` | call and record the result |
| `report_remote_config` `status`, `value`, `error` | `success`, `fetch_failed` or `activation_failed` |
| `report_ads_init` `stage`, `error`, `metica_internal_group`, `forced_holdout` | `started`, `succeeded`, `failed`, `skipped_low_memory` |
| `set_consent_status` `status`, `set_assignment_mode` `mode`, `set_debug_override` `group` | as named (`group` null clears) |
| `add_custom_user_id` `source`, `id`; `add_custom_users` `count` | `count` calls of `AddCustomUserId("login", "id-<i>")` |
| `report_custom_id` `custom_id`, `source`; `report_client_assignment` `group`, `provider_user_id`, `experiment_id` | as named |
| `experiments` `count` | `count` new processes, each reporting `studio_mygame-202611<NN>-50` (NN counting from 01 within the scenario) before reading `Current` |
| `advance_ms` `ms` | advance the UTC clock and the monotonic counter |
| `set_utc` `utc` | set the UTC clock; the monotonic counter moves by the same amount |
| `tick`, `resume`, `pause`, `flush` | the driver's tick, app resumed, app paused, `FlushEvents` |
| `transport_auto_status` `status` | answer new requests at once with this status, or leave them pending (null) |
| `answer` `status`, `fail` `timed_out` | complete the latest request with an HTTP status, or without an answer (error text `network down`) |
| `clear_requests`, `add_listener`, `remove_listener` | as named |

`expected` holds everything observable:

- `events`: every event the listener got, in order, with the payload serialised like a request body (Json.NET rules).
- `requests`: every request: `url`, `api_key`, `body`.
- `results`: `{step, value}` for each step with a result, the value serialised the same way. An assignment is
  `{"group","label","run_metica","enabled","experiment_id","metica_percentage_bp","bucket","user_id","session_id","config_source","is_new_assignment"}`.
- `logs`: every warning and error log line (`level`, `message` with the `[ABAssignment] ` prefix).
- `store`: the store at the end, keys in ordinal order.

Random values are replaced by placeholders before comparing. Go through the outputs in this order: events (payload),
requests (url, then body, request by request), results, logs (message), store values (by key). Scan each string left
to right for a lowercase UUID in `8-4-4-4-12` form or for a run of exactly 32 lowercase hex digits that is not part of
a longer hex run (regex
`[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}|(?<![0-9a-f])[0-9a-f]{32}(?![0-9a-f])`). Leave the
scenario's `user_id` as it is; replace any other match with `{uuid:N}` or `{hex:N}`, where N counts distinct values of
that kind from 1 in order of first appearance, across the whole scenario.
