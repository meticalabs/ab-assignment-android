# AB Assignment for Android

Splits your players into two groups and keeps the split fixed on each device:

- **Metica**: ads are shown through the Metica SDK.
- **Baseline**: ads are shown through your own ad code (for example AppLovin MAX).

You set the split in one Firebase Remote Config parameter. The library decides the group on the device, tags every ad placement with it, and sends small events to Metica so revenue can be compared by group. If your app already decides itself which players get Metica, it can report its own groups instead and skip Firebase ([client-managed assignment](#client-managed-assignment)).

The library has no dependency on Firebase, AppLovin MAX or the Metica SDK. Your app keeps calling those itself; the library only tells it which route to take.

This is the native Android (Kotlin) port of [AB Assignment for Unity](https://github.com/meticalabs/ab-assignment-unity) 2.4.0 ([PR #10](https://github.com/meticalabs/ab-assignment-unity/pull/10), commit 816b846). It behaves the same: the same Firebase value, the same groups for the same user id, and the same events. An iOS port is in [ab-assignment-ios](https://github.com/meticalabs/ab-assignment-ios). This port checks itself against the golden vectors in [`spec/`](spec/), generated from the Unity C# code on the Mono of the Unity editor by `spec/generate.sh`. The iOS port has its own fixture, recorded in the Unity editor ([`ParityFixture/`](https://github.com/meticalabs/ab-assignment-ios/tree/main/ParityFixture)); this port replays a copy of it as well.

AB Assignment is built and maintained by Metica. Metica's documentation: [AB Assignment library](https://docs.metica.com/api/ab-assignment-library).

## Contents

1. [Install](#1-install)
2. [Set up the Firebase parameter](#2-set-up-the-firebase-parameter)
3. [Add the code](#3-add-the-code)
4. [Check that it works](#4-check-that-it-works)
5. [Kill switch and later changes](#5-kill-switch-and-later-changes)
6. [FAQ](#6-faq)
7. [Optional integrations](#optional-integrations): your own player id, client-managed assignment
8. [Reference](#reference): API, events, threading, storage
9. [Repository layout and development](#repository-layout-and-development)
10. [License](#license)

Requirements: Android 5.0 (API 21) or later, Kotlin or Java. Your app needs Firebase Remote Config (not with [client-managed assignment](#client-managed-assignment)), the Metica SDK (for the Metica group) and its own ad code (for the Baseline group).

---

## 1. Install

The library is published through [JitPack](https://jitpack.io/#meticalabs/ab-assignment-android). Add the JitPack repository in your `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

Then add the dependency to your app module:

```kotlin
dependencies {
    implementation("com.github.meticalabs:ab-assignment-android:1.0.0")
}
```

`1.0.0` is a release tag of this repository and pins the version. To update later, change the tag.

Minimum Kotlin version: 2.1. The library is built with Kotlin 2.1.21 and depends on `kotlin-stdlib` 2.1.21, so a Kotlin app must compile with Kotlin 2.1 or later. Older Kotlin compilers are not tested.

Other ways, all from source. They use the library's own coordinates, `com.metica:ab-assignment:1.0.0`:

**Maven local.** Run `./gradlew :ab-assignment:publishToMavenLocal` in a checkout of this repository, then add `mavenLocal()` to your repositories and depend on `com.metica:ab-assignment:1.0.0`.

**Gradle composite build.** Check the repository out next to your app (or add it as a git submodule) and include its build in your `settings.gradle.kts` with `includeBuild("../ab-assignment-android")`. Then depend on `com.metica:ab-assignment:1.0.0` as if it were published; Gradle builds it from source.

**Module copy.** Copying `ab-assignment/` into your project also works, but its build file reads versions from this repository's `gradle/libs.versions.toml`; add those entries to your own catalog. The composite build avoids that.

The library adds `INTERNET` to your manifest and registers one [androidx.startup](https://developer.android.com/topic/libraries/app-startup) initializer (see [App start](#31-app-start)). Its runtime dependencies are `kotlin-stdlib` 2.1.21, `androidx.lifecycle:lifecycle-process` 2.6.2 and `androidx.startup:startup-runtime` 1.1.1.

---

## 2. Set up the Firebase parameter

This is the same parameter as in the Unity package, so a game on both engines uses one value. Create one Remote Config parameter called `metica_assignment` with a JSON value like this:

```json
{"experiment_id":"mystudio_mygame-20261021-50","metica_percentage":50,"enabled":true}
```

| Field | What to put |
|---|---|
| `experiment_id` | `<studio>_<game>-<YYYYMMDD>-<percentage>`. Lower case `a-z`, `0-9`, `_` and `.` only, no `-` inside the names. The date is the day you publish; it is only a label. |
| `metica_percentage` | Share of players in the Metica group, 0 to 100, at most two decimals. It must equal the last part of `experiment_id` (`...-50` goes with `50`). |
| `enabled` | `true`. Set it to `false` to stop Metica ads (see [kill switch](#5-kill-switch-and-later-changes)). |
| `bucketing_experiment_id` | Optional; leave it out for a new test. Only for a percentage change that keeps players in their group (see [later changes](#5-kill-switch-and-later-changes)): the id of the earlier experiment whose buckets this one keeps. Same format as `experiment_id`; its last part is not compared with `metica_percentage`. |

A value that breaks a rule is ignored by the device, which keeps its last valid value. One exception: a malformed `bucketing_experiment_id` is rejected only by builds that read the field (this library from 1.0.0, Unity 2.4.0 or later); Unity 2.3.0 and earlier ignore the field and accept the value.

To set the value, use the command-line tool in the Unity repository, [`tools/ab_assignment.mjs`](https://github.com/meticalabs/ab-assignment-unity/tree/main/tools) (Node 18.3 or later, Firebase Remote Config Admin role). It builds the value, checks it, shows what will change and asks before it publishes; `get`, `disable` and `enable` cover the rest. Its README has the credentials and all options. You can also add the parameter in the Firebase console: data type JSON, the value above as default value, **Use in-app default** unchecked, no conditions.

Rules:

- Do **not** add `metica_assignment` to your Firebase in-app defaults (`setDefaultsAsync`). The library must only see values that came from the server.
- Stop any Firebase A/B test that decides ads or Metica on/off. This parameter must be the only thing that decides it.
- The JSON Schema of the value is in the Unity repository: [`metica_assignment.schema.json`](https://github.com/meticalabs/ab-assignment-unity/blob/main/Packages/com.abassignment.unity/Tools~/firebase/metica_assignment.schema.json). In code, `ABAssignment.isValidConfig(json)` applies the same rules the library uses at runtime.

---

## 3. Add the code

There are five places to change. A runnable version is in the [`sample`](sample/) app.

| When | Call | Section |
|---|---|---|
| App start | `initialize` with your Metica app id and API key | [3.1](#31-app-start) |
| Firebase fetch finishes | `reportRemoteConfig` | [3.2](#32-firebase-fetch-finishes) |
| Ads start | `current.runMetica` to choose the route, and `reportAdsInit` | [3.3](#33-ads-start) |
| Every ad show, banner, MREC, revenue event | `tagPlacement` | [3.4](#34-tag-placements) |
| Player answers your GDPR prompt | `setConsentStatus` | [3.5](#35-consent) |

**One rule to remember:** `ABAssignment.current` and `tagPlacement` decide the player's group the first time you call them. Do not call them at app start: Firebase has not answered yet, so the player would be unassigned for the whole session. `ABAssignment.userId` is safe to read at any time.

### 3.1 App start

```kotlin
class MyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ABAssignment.initialize(this, ABAssignmentOptions(METICA_APP_ID, METICA_API_KEY))
    }
}
```

From Java: `ABAssignment.initialize(this, new ABAssignmentOptions(METICA_APP_ID, METICA_API_KEY));`

That is the only setup call. From then on the library sends its events to Metica by itself, for every group, without the Metica SDK. Events logged before `initialize` wait in a queue on the device.

The session (user id, event queue) starts when the app process starts, before `Application.onCreate`, through an androidx.startup initializer; this is what the Unity package does before the first scene loads. The 10-second fetch timer starts at the first foreground after the session starts. The session lasts as long as the process: a process that Android keeps cached and reuses for the next launch continues the same session.

Keep androidx.startup's `InitializationProvider` in your merged manifest: the library learns from `ProcessLifecycleOwner`, which starts through it, when the app comes to the foreground and goes to the background, and without it the deadlines, the day change and send-on-background stop working. If you need to start the session yourself, remove only the library's initializer entry:

```xml
<provider
    android:name="androidx.startup.InitializationProvider"
    android:authorities="${applicationId}.androidx-startup"
    tools:node="merge">
    <meta-data
        android:name="com.metica.abassignment.ABAssignmentInitializer"
        tools:node="remove" />
</provider>
```

The session then starts on the first call, and calls made before `initialize` gave the library a `Context` are logged as errors and ignored.

**Custom domain (dedicated clusters).** If your Metica setup runs on a dedicated cluster under your own domain, set the same domain you give the Metica SDK: `ABAssignmentOptions(METICA_APP_ID, METICA_API_KEY, customDomain = "metica.example.com")`. Leave it unset otherwise. An invalid value makes `initialize` throw an `IllegalArgumentException` that names the broken rule; nothing is sent and you can call `initialize` again with a fixed value. See [Custom domain](#custom-domain).

**Which user id to give Metica and MAX.** Both SDKs must get the same user id, on both routes, and the library must know it.

- **Your app has its own stable player id:** give that id to `MeticaInitConfig` and, on your own MAX route, to MAX, and report it with `ABAssignment.reportCustomId` on every launch (see [Link your own player id](#link-your-own-player-id)).
  Stable means: it exists before the first Metica SDK init of every launch, a fresh install included, and it never changes.
- **Your app has no such id:** give both SDKs `ABAssignment.userId`, a random id the library creates once per install.
  If your own id appears later (for example after a login) or can change, keep `ABAssignment.userId` in the SDKs and report your id with `reportCustomId` as a link.
- **Your app is already live and gives the SDKs an id:** keep that id.
  A different id makes your existing players new users for Metica, so do not switch without agreeing it with Metica.

`ABAssignment.userId` is stored in the app's SharedPreferences. Cleared app data creates a new id, and the player can land in the other group. A reinstall also creates a new id unless Android Auto Backup restores the app's data.

With [client-managed assignment](#client-managed-assignment) you keep your own ids and report them with `reportClientAssignment` instead.

- The Metica SDK takes the user id at its first init of the launch. Pass the id from that first init, and pass the same id every time if you initialize the Metica SDK more than once.
- On your own MAX route, set the MAX user id before you initialize MAX and do not change it later. Check that no other library sets it.
- Keep the same id for the life of the install, even when your own player id appears later. The Metica SDK keeps its state per user id, so a different id makes the player a new Metica user, and MAX sees two ids for one player.

Never leave the user id out. Without one, the Metica SDK generates its own and gives it to MAX, and on your own MAX route MAX gets none. In both cases the ad revenue cannot be matched to the player's group.

**Optional: copies for your own analytics.** Metica always gets the events. If you also want them in your own analytics:

```kotlin
ABAssignment.addEventLoggedListener { eventName, payload ->
    // payload is a read-only map; copy it if your analytics needs a mutable one.
    YourAnalytics.logEvent(eventName, HashMap(payload))
}
```

A listener cannot block or change what Metica receives. If it throws, the library logs the error and carries on.

### 3.2 Firebase fetch finishes

Tell the library how the Remote Config fetch ended. If your app already fetches Remote Config, add these three calls to that code; do not fetch a second time.

```kotlin
val rc = FirebaseRemoteConfig.getInstance()
rc.fetch(0).addOnCompleteListener { fetchTask ->
    if (!fetchTask.isSuccessful) {
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "fetch failed")
        return@addOnCompleteListener
    }
    rc.activate().addOnCompleteListener { activateTask ->
        if (!activateTask.isSuccessful) {
            ABAssignment.reportRemoteConfig(RemoteConfigStatus.ACTIVATION_FAILED, null, "activate failed")
            return@addOnCompleteListener
        }
        // Pass the value only if it came from the server.
        val value = rc.getValue("metica_assignment")
        var remoteValue: String? = null
        if (value.source == FirebaseRemoteConfig.VALUE_SOURCE_REMOTE) {
            remoteValue = value.asString()
        }
        ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, remoteValue, null)

        // Your other Remote Config handlers go after this line.
    }
}
```

- Start the fetch as early as possible. The sooner it finishes, the more first sessions get a group.
- `fetch(0)` fetches a fresh value on every cold start. Firebase throttles an app that fetches more often than about 5 times an hour; a throttled fetch is reported as `FETCH_FAILED` and the device keeps its saved value. If your app already uses a fetch interval, keep it.
- `activate()` returning `false` (nothing new) is not a failure.
- Report to the library before your other handlers, so an exception in them cannot stop it.
- Call it on the main thread. Firebase's completion listeners run there by default.

### 3.3 Ads start

This is where the group is decided. Read `ABAssignment.current` once, then start **either** the Metica SDK **or** your own ad code, and report the start and the result with `reportAdsInit`.

The snippets pass `assignment.userId` (the same value as `ABAssignment.userId`) to both SDKs. If your app has its own stable id, pass that id in both places instead (see [3.1](#31-app-start)).

```kotlin
// Call on the main thread when the app is ready to start ads (after your consent flow), not at app start.
fun initializeAds(activity: Activity) {
    val assignment = ABAssignment.current ?: return
    if (assignment.runMetica) {
        startMetica(activity, assignment)
    } else {
        // Baseline, unassigned (no Firebase value yet) and kill switch off.
        startMax(activity, assignment)
    }
}
```

**Metica route.** The Metica SDK sets the MAX user id and starts MAX itself, so do not set the MAX user id or initialize MAX on this route.

```kotlin
private fun startMetica(activity: Activity, assignment: AssignmentResult) {
    val config = MeticaInitConfig(METICA_API_KEY, METICA_APP_ID, assignment.userId)
    val mediation = MeticaMediationInfo(MeticaMediationInfo.MeticaMediationType.MAX, MAX_SDK_KEY)

    ABAssignment.reportAdsInit(AdsInitStage.STARTED)
    MeticaSdk.initialize(activity, config, mediation) { response ->
        // Metica's own group (TRIAL/HOLDOUT) and whether init fell back to a forced holdout.
        ABAssignment.reportAdsInit(
            AdsInitStage.SUCCEEDED, null,
            response.smartFloors?.userGroup?.name, response.smartFloors?.isForcedHoldout
        )
    }
}
```

The Metica SDK does not report a failed init as an error. It returns a forced holdout instead, which is reported as `SUCCEEDED` with `forcedHoldout = true`, so pass those two values. Report `FAILED` only for an unexpected exception. If a callback can arrive off the main thread, post the report to the main thread.

**Baseline route (your MAX code).** Keep your existing MAX init; add the user id and the two `reportAdsInit` calls.

```kotlin
private fun startMax(activity: Activity, assignment: AssignmentResult) {
    val sdk = AppLovinSdk.getInstance(activity)
    sdk.settings.userIdentifier = assignment.userId   // before initializing MAX

    ABAssignment.reportAdsInit(AdsInitStage.STARTED)
    sdk.initialize(initConfiguration) { _ ->
        ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED)
    }
    // On an init error in your own code: ABAssignment.reportAdsInit(AdsInitStage.FAILED, message)
}
```

Use whatever call your MAX version uses to set the user id; it must be set before MAX starts.

Rules for `reportAdsInit`: `STARTED` just before you start the ad SDK, then exactly one of `SUCCEEDED` or `FAILED`. Main thread only. If no outcome is reported within 30 seconds, the library sends `pending_timeout` itself. If you report `SKIPPED_LOW_MEMORY` and start the ad SDK later anyway, report `STARTED` plus one outcome then: that second attempt is sent and gets its own 30-second timeout. Only one such retry is sent per session.

### 3.4 Tag placements

`tagPlacement` puts the group in front of a placement name: `tagPlacement("LevelComplete")` returns `metica|LevelComplete`, `baseline|LevelComplete` or `unassigned|LevelComplete`. Use the tagged string everywhere a placement name goes to an ad SDK or a revenue event, so every report can be split by group. Read `current` once on the main thread before your first ad call: if `tagPlacement` runs on another thread before the group is decided it cannot decide it there, logs an error and returns an `unassigned|` tag, and that tag stays on the placement for the whole session even after the group is decided.

```kotlin
val tagged = ABAssignment.tagPlacement(placement)
if (ABAssignment.current?.runMetica == true) {
    // Metica route: pass `tagged` as the placement of the Metica SDK's show call.
} else {
    interstitialAd.showAd(tagged)   // MAX route
}
```

Banner and MREC: set the placement right after you create the ad view (on the Metica route, again after every re-create). Revenue events you send yourself (Firebase, Adjust, Metica analytics): use the tagged placement there too. In a MAX revenue callback, the ad's placement is the tagged string you passed when showing the ad.

### 3.5 Consent

Only if your app has its own GDPR prompt. Call this when the player answers, and again if they change it in settings:

```kotlin
ABAssignment.setConsentStatus(ConsentStatus.GRANTED)   // or ConsentStatus.DENIED
```

The library saves the answer on the device and sends it with every event as `consent_status` (`unknown` until you set it). It does not stop or delay anything; consent is applied on the Metica side. This is not the TCF/UMP ad consent string; keep passing that to your ad SDKs as you do now. If your app has no GDPR prompt, skip this step.

---

## 4. Check that it works

Run a debuggable build on a device or emulator. Every library log line starts with `[ABAssignment]` and uses the tag `ABAssignment`: `adb logcat -s ABAssignment`. The log texts are the same as in the Unity package, so they name the API the Unity way (`Initialize`, `ReportAdsInit`, `Current`); `ABAssignment.Initialize` in a log line is `ABAssignment.initialize` here.

| Check | What you should see |
|---|---|
| `initialize` was called | `Events go to Metica ingestion at https://api-global-gateway.prod-eu.metica.com for app <your app id>.` (your own domain if you set `customDomain`) |
| Firebase value arrived in time | `Remote config "<experiment_id>" received before the group was needed; it applies to this session.` |
| Group decided, fresh install online | `Group metica, route metica, ...` or `Group baseline, route own, ...` with your experiment id and `source "remote_this_session"` |
| Second launch | The same group; `source "cached_remote"`, or `"remote_this_session"` if Firebase answered before ads started |
| Firebase not answered yet when ads start | `Group unassigned, route own, ..., source "unassigned_waiting"`. The app uses its own ad code this session; the next session gets a group. |
| Events reach Metica | `Sent <n> event(s) to Metica (HTTP 202, route ga).` (`ga` is the main host, `relay` the fallback; `primary` with a custom domain) |
| Wrong app id or API key | `Metica ingestion rejected <n> event(s) with HTTP 401 ...` (or 403). Fix the values passed to `initialize`. |
| `initialize` missing | `ABAssignment.Initialize has not been called yet; events are queued until it is.` |
| Ads shown | The placement in your ad logs starts with `metica|` or `baseline|` |
| Client-managed group reported | `Client-managed group metica, experiment ""` (with `, provider user id not known yet` when you passed no provider id) |

Debuggable builds also log one line per request with the host, the number of events and their names (never the URL query, the body or the API key). The library's own assignment and request log lines never contain the generated user id, the provider user id, a game-supplied id or a request body, in any build; use an `EventLoggedListener` to see an event's fields. Exception and transport error texts are logged as received and are not filtered.

To test a fresh install: `adb shell pm clear <your.package.name>`. This also creates a new user id, so the device may land in the other group.

To force a route while testing (debuggable builds only), call `ABAssignment.setDebugOverride(Group.METICA)` or `Group.BASELINE`. The override is saved on the device and read when the group is decided, so it applies from the next launch, or in this session if the group is not decided yet (nothing has read `current` or called `tagPlacement` or `reportAdsInit`). It changes the route only, not the group label. The kill switch wins over it: when the group is decided from a value with `"enabled": false`, the route stays off even with the override set (a warning says the override was ignored), and the override applies again once the group is decided from a value with `"enabled": true`. It has no effect while the device is unassigned (no Firebase value saved yet) or in client-managed mode. `setDebugOverride(null)` clears it, with the same timing.

---

## 5. Kill switch and later changes

| You want to | Do this |
|---|---|
| Stop Metica ads for everyone | Publish the same value with `"enabled": false`, or `node ab_assignment.mjs disable --project <id>` |
| Turn Metica ads back on | Publish the same value with `"enabled": true`, or `node ab_assignment.mjs enable --project <id>` |
| Change the percentage and split all players again | Publish a new `experiment_id` with today's date and the new percentage (with the tool: `set ... --new-experiment`). |
| Change the percentage and keep players in their group | Publish a new `experiment_id` with today's date and the new percentage, plus `"bucketing_experiment_id"` set to the published value's `bucketing_experiment_id`, or to the published `experiment_id` if the value has none (first change) (with the tool: `set ... --ramp`). A higher percentage only moves Baseline players to Metica. Players on a build whose library ignores the field (Unity 2.3.0 and earlier, or an Android or iOS build from before 1.0.0) are split again. |

- With `enabled: false` every device runs your own ad code. Groups and labels stay the same, so the data stays comparable.
- A new value applies on the device's next launch (or in the current session, if it arrives before ads start). Expect a few days until all active players have it.
- Do not delete the parameter to stop the test. Devices keep their saved value and carry on. Use `"enabled": false`.

---

## 6. FAQ

**Do I need the Metica SDK for the events?**
No. The library sends its own events with `HttpURLConnection`. You need the Metica SDK only to show ads on the Metica route.

**Why is my first session unassigned?**
The group is decided the first time you read `current` (or call `tagPlacement` / `reportAdsInit`). If Firebase has not answered by then, the session is unassigned and runs your own ad code. Start the Remote Config fetch earlier, or start ads later. The value is saved, so the next session gets a group.

**Can a player change groups?**
Not during a session. Between sessions the group only changes when you publish a new `experiment_id`, or when the user id changes (cleared app data or a reinstall without backup).

**What happens offline?**
Events stay in a queue on the device while it is offline or Metica cannot be reached, and are sent later with retries. The queue holds at most 100 events; beyond that the oldest are dropped. A 4xx answer other than 408 or 429 (for example a wrong API key) drops the batch with an error log.

**Can I call the API from a background thread?**
`initialize`, `reportRemoteConfig`, `reportAdsInit`, `setConsentStatus`, `addCustomUserId`, `reportCustomId`, `setAssignmentMode`, `reportClientAssignment`, the listener calls and the first read of `current` must be on the main thread; other threads get an error log and the call is ignored. Once the group is decided, `current` and `tagPlacement` are safe from any thread, including ad revenue callbacks.

**Why is `current` nullable?**
As in the Unity package, reading it off the main thread before the group is decided returns null (with an error log), and so does reading it before the library has a `Context`. On the main thread, after app start, it is never null.

**Can I check a value without publishing it?**
`node ab_assignment.mjs set ... --dry-run`, or in code `ABAssignment.isValidConfig(json)`, which returns `isValid` and the `error`.

---

## Optional integrations

Neither of these is needed for the setup above when it gives `ABAssignment.userId` to the Metica SDK and MAX. When it gives them your own stable id, [Link your own player id](#link-your-own-player-id) is required (see [3.1](#31-app-start)).

### Link your own player id

If your app has its own player id (a login or backend id), report it when it is known:

```kotlin
ABAssignment.reportCustomId(yourPlayerId, "login")   // the label is optional
```

It sends one `upliftCustomIdMapping` event that pairs your id with `ABAssignment.userId`. Call it at any time, before or after `initialize` and after ads have started. It never changes the group or `ABAssignment.userId`. Call it on every launch: the library sends it once per session and does not keep it for later sessions, except that the unsent event waits in the on-device event queue until Metica accepts it (see [Storage](#storage)). The id, and the label if you give one, must not be blank and must be at most 200 characters; otherwise the call is ignored with an error log. Pass an opaque or hashed id, not an email address or phone number.

`addCustomUserId(source, id)` also works as in the Unity package; it stores the pair and adds all pairs to every `upliftAssignment` (`custom_user_ids`) instead of sending them at once. For the id you give the SDKs, use `reportCustomId`, not `addCustomUserId`. `custom_user_ids` holds at most 200 characters; a pair that does not fit is left out whole, with an error log, never cut (as in ab-assignment-unity PR #9; Unity 2.3.0 cuts the value).

### Client-managed assignment

Use this instead of the Firebase parameter if your app already decides itself which players get Metica. Skip [section 2](#2-set-up-the-firebase-parameter) and [3.2](#32-firebase-fetch-finishes). `initialize`, placement tagging and consent work as described above. Keep your existing ad startup and user ids; the calls below are added to it.

1. On every launch (the mode is not saved), before anything reads `current` or `tagPlacement` or calls `reportAdsInit`:

   ```kotlin
   ABAssignment.setAssignmentMode(AssignmentMode.CLIENT_MANAGED)
   ABAssignment.initialize(this, ABAssignmentOptions(METICA_APP_ID, METICA_API_KEY))
   ```

2. Before you start ads, report the group your app chose and the user id your ad SDK uses for this player, or `null` if you do not know it yet:

   ```kotlin
   if (useMetica) {   // from your own split
       ABAssignment.reportClientAssignment(Group.METICA, null)            // the Metica SDK id is known only after init
   } else {
       ABAssignment.reportClientAssignment(Group.BASELINE, myMaxUserId)   // the id you give MAX
   }
   ```

   Your own MAX route must have a user id; report that id here. If your app has no id of its own for MAX, use `ABAssignment.userId`.

3. Call `reportAdsInit(AdsInitStage.STARTED)` just before you start the ad SDK, then `SUCCEEDED` or `FAILED` when its init ends. On the Metica route, report the id once init returns it: `ABAssignment.reportClientAssignment(Group.METICA, response.userId)`.

After the report, `current` and `tagPlacement` use your group, and the group stays fixed for the session. Until then `current` is unassigned with `configSource` `client_managed_pending`, nothing is sent, and an ads-init outcome is rejected. Repeating a report sends nothing; the same group with a new provider id sends one more `upliftAssignment`; another group or experiment is an error. The library never reads device or advertising ids. Every event keeps `ABAssignment.userId` as its user id; your id is sent separately as `provider_user_id`. The full rules are in the Unity package reference ([client-managed mode](https://github.com/meticalabs/ab-assignment-unity/blob/main/Packages/com.abassignment.unity/README.md#client-managed-mode)) and apply unchanged.

---

## Reference

### API

| Unity (C#) | Android (Kotlin; Java: static methods on `ABAssignment`) |
|---|---|
| `ABAssignment.Initialize(options)` | `ABAssignment.initialize(context, options)` |
| `new ABAssignmentOptions(appId, apiKey) { CustomDomain = ... }` | `ABAssignmentOptions(appId, apiKey, customDomain = null)` |
| `ABAssignment.Current` | `ABAssignment.current` (`AssignmentResult?`, see the FAQ) |
| `ABAssignment.UserId` | `ABAssignment.userId` |
| `ABAssignment.TryGetCurrent(out result)` | `ABAssignment.tryGetCurrent()` (null while not decided) |
| `ABAssignment.EventLogged += handler` / `-=` | `addEventLoggedListener(listener)` / `removeEventLoggedListener(listener)`; `EventLoggedListener` is a fun interface `(eventName, payload: Map<String, Any?>)` |
| `SetConsentStatus(ConsentStatus)` | `setConsentStatus(ConsentStatus)` |
| `TagPlacement(placement)` | `tagPlacement(placement)` |
| `AddCustomUserId(source, id)` | `addCustomUserId(source, id)` |
| `ReportCustomId(customId, source = null)` | `reportCustomId(customId, source = null)` |
| `SetAssignmentMode(AssignmentMode)` | `setAssignmentMode(AssignmentMode)` |
| `ReportClientAssignment(group, providerUserId, experimentId = null)` | `reportClientAssignment(group, providerUserId, experimentId = null)` |
| `ReportRemoteConfig(status, valueOrNull, errorOrNull)` | `reportRemoteConfig(status, valueOrNull, errorOrNull)` |
| `ReportAdsInit(stage, errorOrNull = null, meticaInternalGroup = null, forcedHoldout = null)` | `reportAdsInit(stage, errorOrNull = null, meticaInternalGroup = null, forcedHoldout = null)` |
| `SetDebugOverride(Group?)` | `setDebugOverride(Group?)` (debuggable builds) |
| `IsValidConfig(json, out error)` | `isValidConfig(json)` returns `ConfigValidation(isValid, error)` |
| `SetEventSink` / `IAssignmentEventSink` (obsolete) | not ported |
| `Group.Metica`, `RemoteConfigStatus.FetchFailed`, ... | `Group.METICA`, `RemoteConfigStatus.FETCH_FAILED`, ... |
| `AssignmentResult.RunMetica`, `.Label`, `.ConfigSource`, ... | `runMetica`, `label`, `configSource`, `experimentId`, `meticaPercentageBasisPoints`, `bucket`, `userId`, `sessionId`, `enabled`, `isNewAssignment` |

Java callers get overloads for the optional parameters (`@JvmOverloads`).

### Groups, bucketing and the decision

- `bucket = uint64_be(SHA256(UTF8(bucketing_experiment_id + ":" + user_id))[0..8]) % 10000`; `group = bucket < metica_percentage × 100 ? METICA : BASELINE`. The salt is `bucketing_experiment_id`, which is the full `experiment_id` unless the value sets another one, so the group is a pure function of `(user_id, bucketing_experiment_id, metica_percentage)`, the same on Unity, Android and iOS.
- **Percentage change that keeps the buckets (ramp):** a new `experiment_id` whose `bucketing_experiment_id` is the published value's `bucketing_experiment_id`, or the published `experiment_id` on the first ramp, gives every device the bucket it already has. A higher percentage then moves only Baseline devices with a bucket between the old and the new share to Metica; no Metica device moves to Baseline. A lower percentage moves only Metica devices between the two shares to Baseline. Without `bucketing_experiment_id` a new `experiment_id` is an independent draw for every device.
- The group is decided on first need from a valid Firebase value received earlier in this session (`remote_this_session`), otherwise the value cached from an earlier session (`cached_remote`). With neither, the session is unassigned (`unassigned_waiting`); `unassigned_error` means deciding failed (for example storage). After that it never changes during the session.
- `runMetica` = `group == METICA && enabled`. The kill switch changes the route only, never the group or the label.

### Events

The four events `upliftAssignment`, `upliftConfigFetch`, `upliftAdsInit` and `upliftCustomIdMapping`, their fields, when they are sent and every rule about them are exactly those of the Unity package; see its [events reference](https://github.com/meticalabs/ab-assignment-unity/blob/main/Packages/com.abassignment.unity/README.md#events). The payloads are byte-identical with the Unity code in ab-assignment-unity 2.4.0 (PR #10), which includes PR #9 (Unity 2.3.0 can cut `custom_user_ids` in the middle of an id; see [Link your own player id](#link-your-own-player-id)); [`spec/golden-vectors/scenarios.json`](spec/golden-vectors/scenarios.json) has full examples. `upliftAssignment` carries `bucketing_experiment_id` (the id that salts the bucket: the value's `bucketing_experiment_id`, else `experiment_id`) and `bucket` (long, 0 to 9999) after `metica_percentage`; like `metica_percentage`, not when unassigned or client-managed.

Delivery: `POST https://api-global-gateway.prod-eu.metica.com/ingest/v1/events?appId=<appId>&userId=<userId>&platform=android` with `Content-Type: application/json` and `X-API-KEY`, a body `{"events":[...]}` of at most 10 events, each with only `eventType`, `eventId`, `appId`, `eventTime` (epoch ms), `userId`, `platform`, `appVersion` and `customPayload` (with `consent_status` at send time). `appVersion` is the app's `versionName` (`PackageInfo.versionName`), read once at session start and stored with each queued event, so an event keeps the version of the build that logged it; it is left out when `versionName` is missing or empty, and cut at 200 characters like a payload string. The Metica SDK sends the same field on its own events, so its events can be split by build too. `EventLogged` listeners do not get it. One request at a time; 2xx or a 4xx other than 408/429 removes the batch; anything else retries after `2^n` seconds with 50–100 % jitter, at most 5 minutes. After two sends in a row without an HTTP answer, or one timeout (20 s), requests move to `https://relay.prod-eu.metica.com`; a 5xx from the relay counts as no answer. The queue (at most 100 events, oldest dropped first) is persisted and sent again after a restart with the same `eventId`s, and sent at once when the app goes to the background.

Nothing else is sent: no library version, no device fields, no advertising or vendor id. The library never reads those ids. As with any HTTP request, Metica's servers see the device's IP address.

### Custom domain

The rules are the Metica SDK's and the Unity package's: surrounding whitespace and a trailing `/` or `.` are removed and the value is lowercased; a path, query, fragment, credentials, whitespace inside, non-ASCII characters, `_` in the host, a scheme other than `https`/`http`, or a port outside 1–65535 make it invalid. Null or blank means Metica production. A custom domain has no relay host. `http` works only if your network security config allows cleartext traffic to that host. [`spec/golden-vectors/custom-domain.json`](spec/golden-vectors/custom-domain.json) lists accepted and rejected inputs with the exact messages.

### Threading

State changes are main-thread only (`Looper.getMainLooper()`); other threads get an error log and the call is ignored. Once decided, `current` and `tagPlacement` are safe from any thread. Listeners are called on the main thread. Network requests run on one background thread and report back on the main thread.

### Lifecycle

A main-looper tick (every 100 ms) checks the 10 s fetch and 30 s ads-init deadlines and the UTC day change, and sends queued events. It runs only while the app is in the foreground, and the 10 s fetch window starts at the first foreground after the session starts, so a process started in the background (a push, a job) does not send a fetch timeout, and if the player opens the app later, Firebase has the full 10 s. `ProcessLifecycleOwner` reports the app going to the background (queued events are sent at once and the tick stops) and coming back (day change check, send, tick again). Unity does the same from a hidden object's `Update`, `OnApplicationPause` and `OnApplicationFocus`; see the CHANGELOG for the small differences.

### Storage

SharedPreferences file `com.metica.abassignment`, with the Unity package's keys and value formats: `metica_assignment_user_id_v1`, `metica_assignment_config_v1`, `metica_assignment_v1` (enrolments, last 8), `metica_assignment_daily_v1`, `metica_assignment_custom_ids_v1`, `metica_assignment_debug_v1`, `metica_assignment_consent_v1`, `metica_assignment_queue_v1`.

Ids kept on the device: the generated user id and the `addCustomUserId` pairs stay until the app data is cleared. The event queue keeps each unsent event with the ids it carries (the user id, and `custom_id`, `provider_user_id` or `custom_user_ids`) across app restarts, until Metica accepts or rejects it or the queue drops it as the oldest of more than 100. If reading the stored queue fails at session start, it is left as it is for a later session; that session's events are sent but not stored.

If a write to storage fails, the library logs `Could not write to storage; ...` as an error and tries again with the next write. The session goes on with the values it holds in memory; a value that was never written is lost when the app restarts (a new user id, or the previous Firebase value).

Moving a Unity game to this library: the Unity package keeps the same keys in Unity's PlayerPrefs, which on Android are a separate SharedPreferences file (`<package name>.v2.playerprefs`; to be verified for the Unity version in use). A future Unity wrapper can carry the user id over with `ABAssignment.seedUserId(context, id)` (restricted to the `com.metica` library group) before the session starts; it then has to remove this library's initializer entry from the merged manifest (as shown in [App start](#31-app-start)) so the session does not start first.

---

## Repository layout and development

```
ab-assignment/          the library (com.metica:ab-assignment)
sample/                 sample app (Firebase Remote Config, simulated ad SDKs)
spec/                   golden vectors and how they were generated
gradle/libs.versions.toml  versions
```

Build and test with JDK 17:

```bash
./gradlew build test lint                      # everything
./gradlew :ab-assignment:testDebugUnitTest     # library tests
./gradlew :ab-assignment:publishToMavenLocal   # com.metica:ab-assignment:1.0.0 in ~/.m2
./gradlew :sample:assembleDebug
```

The sample builds without Firebase configuration. To fetch a real value, put your `google-services.json` in `sample/` (it is git-ignored); the Google services plugin is applied only when that file exists.

The tests are a port of the Unity package's EditMode tests plus the golden-vector tests, which replay the JSON files in `spec/`: the golden vectors and the copy of the iOS parity fixture.

Rules for changes:

- **Parity.** Behaviour must match [ab-assignment-unity](https://github.com/meticalabs/ab-assignment-unity). To change behaviour, change the Unity package first (or agree the change for all platforms), regenerate the golden vectors from the Unity code ([`spec/GENERATING.md`](spec/GENERATING.md)), then change this port and its tests. Never edit a golden vector by hand to make a test pass.
- The library has no runtime dependency on Firebase, AppLovin, the Metica SDK, OkHttp or Ktor.
- Keep the Unity log texts, event names, payload fields and storage keys unchanged.
- Official Kotlin style, 4-space indent, braces on every `if`/`else`. `./gradlew lint` must pass.

## License

Proprietary, source available for reference. See [LICENSE.md](LICENSE.md).
