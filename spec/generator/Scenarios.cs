// End-to-end scenarios: a list of steps run against the real engine with an in-memory store, a fake clock and a fake
// transport, and everything observable that came out: listener events, requests, call results, warnings and errors,
// and the store at the end. Random ids are replaced by placeholders (see spec/README.md).
using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Text.RegularExpressions;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using UnityEngine;

namespace AB.Assignment.VectorGen {
    internal sealed class FakeStore : IKeyValueStore {
        public readonly Dictionary<string, string> Values = new Dictionary<string, string>();
        public string GetString(string key) {
            if (Values.TryGetValue(key, out string v)) {
                return v;
            }
            return null;
        }
        public void SetString(string key, string value) => Values[key] = value;
        public void DeleteKey(string key) => Values.Remove(key);
        public void Save() { }
    }

    internal sealed class FakeClock : IClock {
        public DateTime UtcNow { get; set; }
        public long ElapsedMilliseconds { get; set; }
    }

    internal sealed class FakeRequest {
        public string Url;
        public string ApiKey;
        public string Body;
        public Action<IngestResponse> Complete;
    }

    internal sealed class FakeTransport : IIngestTransport {
        public readonly List<FakeRequest> Requests = new List<FakeRequest>();
        public long? AutoStatus = 202;

        public void Post(string url, string apiKey, string body, Action<IngestResponse> onComplete) {
            var request = new FakeRequest { Url = url, ApiKey = apiKey, Body = body, Complete = onComplete };
            Requests.Add(request);
            if (AutoStatus.HasValue) {
                onComplete(new IngestResponse { Status = AutoStatus.Value });
            }
        }
    }

    internal static class Scenarios {
        private static readonly DateTime Start = new DateTime(2026, 10, 16, 10, 0, 0, DateTimeKind.Utc);
        private const string ExperimentA = "studio_mygame-20261016-50";
        private const string ExperimentB = "studio_mygame-20261020-90";
        private const string AppId = "testApp";
        private const string ApiKey = "test-api-key";

        private static string Config(string id, string percentage, bool enabled) {
            string enabledText = "false";
            if (enabled) {
                enabledText = "true";
            }
            return "{\"experiment_id\":\"" + id + "\",\"metica_percentage\":" + percentage + ",\"enabled\":" +
                   enabledText + "}";
        }

        private static readonly string ConfigA = Config(ExperimentA, "50", true);
        private static readonly string ConfigAOff = Config(ExperimentA, "50", false);
        private static readonly string ConfigB = Config(ExperimentB, "90", true);

        private static string Cached(string json) {
            return Json.Write(new Dictionary<string, object> { { "value", json }, { "received_at_utc", "2026-10-15T00:00:00Z" } });
        }

        // ---- step builders ----

        private static JObject Op(string op, params (string, object)[] args) {
            var o = new JObject { ["op"] = op };
            foreach ((string key, object value) in args) {
                if (value == null) {
                    o[key] = JValue.CreateNull();
                } else {
                    o[key] = JToken.FromObject(value);
                }
            }
            return o;
        }

        private static JObject Seed(string key, string value) => Op("seed_store", ("key", key), ("value", value));
        private const string AppVersion = "1.0.36";

        private static JObject NewProcess(bool initialize = true, bool listen = true, string platform = "android",
            string appVersion = AppVersion) =>
            Op("new_process", ("initialize", initialize), ("listen", listen), ("platform", platform),
                ("app_version", appVersion));
        private static JObject Init(string customDomain = null, string appId = AppId, string apiKey = ApiKey) =>
            Op("initialize", ("app_id", appId), ("api_key", apiKey), ("custom_domain", customDomain));
        private static JObject Remote(string status, string value, string error) =>
            Op("report_remote_config", ("status", status), ("value", value), ("error", error));
        private static JObject Current() => Op("current");
        private static JObject Tag(string placement) => Op("tag_placement", ("placement", placement));
        private static JObject Ads(string stage, string error = null, string group = null, bool? forced = null) =>
            Op("report_ads_init", ("stage", stage), ("error", error), ("metica_internal_group", group), ("forced_holdout", forced));
        private static JObject Advance(long ms) => Op("advance_ms", ("ms", ms));
        private static JObject SetUtc(string iso) => Op("set_utc", ("utc", iso));
        private static JObject Tick() => Op("tick");

        /// <summary>First id of the form user-N whose group under the experiment is the wanted one.</summary>
        private static string FindUserId(string experimentId, int bp, Group wanted) {
            for (int i = 0; i < 100000; i++) {
                string id = "user-" + i;
                if (Bucketing.GroupFor(Bucketing.Bucket(experimentId, id), bp) == wanted) {
                    return id;
                }
            }
            throw new InvalidOperationException();
        }

        public static JObject All() {
            string metica = FindUserId(ExperimentA, 5000, Group.Metica);
            string baseline = FindUserId(ExperimentA, 5000, Group.Baseline);
            var list = new JArray();
            void S(string name, string description, string userId, params JObject[] steps) {
                list.Add(Run(name, description, userId, new JArray(steps)));
            }

            S("fresh_install_remote_before_need",
                "Value reported before the group is needed decides it; ads init, tags, a day-change ping and a new session from the cache.",
                metica,
                Seed("metica_assignment_user_id_v1", metica), NewProcess(), Op("user_id"),
                Advance(1200), Remote("success", ConfigA, null), Current(), Tag("MissionComplete"), Tag(null), Tag(""),
                Tag("baseline|banner"), Ads("started"), Advance(3120), Ads("succeeded", null, "TRIAL", false),
                Advance(10000), Tick(), SetUtc("2026-10-17T00:00:05Z"), Tick(), Tick(), NewProcess(), Current());

            S("unassigned_then_cached",
                "Group needed before any value: unassigned_waiting; the late value is cached and applies next session.",
                baseline,
                Seed("metica_assignment_user_id_v1", baseline), NewProcess(), Current(), Tag("AdBreak"),
                Remote("success", ConfigA, null), Current(), NewProcess(), Remote("fetch_failed", null, "offline"), Current());

            S("kill_switch_and_debug_override",
                "enabled=false keeps group and label but turns the route off; the debug override applies only when enabled.",
                baseline,
                Seed("metica_assignment_user_id_v1", baseline), Seed("metica_assignment_config_v1", Cached(ConfigA)),
                NewProcess(), Op("set_debug_override", ("group", "metica")), Current(), NewProcess(),
                Remote("success", ConfigAOff, null), Current(), Ads("started"), Ads("succeeded"), NewProcess(),
                Remote("success", ConfigA, null), Current(), Op("set_debug_override", ("group", null)), NewProcess(), Current());

            S("config_fetch_timeout_and_late_result",
                "No fetch result within 10 s sends timeout; at most one late result follows; an invalid value is reported with its error.",
                metica,
                Seed("metica_assignment_user_id_v1", metica), Seed("metica_assignment_config_v1", Cached(ConfigA)),
                NewProcess(), Current(), Advance(9999), Tick(), Advance(1), Tick(), Tick(),
                Remote("success", "{\"experiment_id\":\"bad\"}", null), Remote("success", ConfigB, null),
                NewProcess(), Advance(2140), Remote("success", "", "ignored error"), Remote("fetch_failed", null, "late"),
                NewProcess(), Remote("activation_failed", null, new string('e', 300)), Current());

            S("ads_init_rules",
                "pending_timeout after 30 s, one late outcome, a low-memory skip with one retry, duplicate reports ignored.",
                metica,
                Seed("metica_assignment_user_id_v1", metica), Seed("metica_assignment_config_v1", Cached(ConfigA)),
                NewProcess(), Ads("started"), Advance(29999), Tick(), Advance(1), Tick(), Ads("succeeded", null, "TRIAL", false),
                Ads("failed", "late"), NewProcess(), Ads("started"), Ads("skipped_low_memory"), Ads("started"), Advance(1500),
                Ads("started"), Ads("failed", "init threw " + new string('x', 300), "TRIAL", true), Ads("succeeded"),
                NewProcess(), Ads("skipped_low_memory"), Ads("started"), Ads("skipped_low_memory"), Ads("started"),
                Ads("succeeded", null, "HOLDOUT", true));

            S("custom_ids",
                "AddCustomUserId pairs (stored, encoded, sorted) and ReportCustomId mappings (once per pair per session, invalid calls rejected).",
                metica,
                Seed("metica_assignment_user_id_v1", metica), Seed("metica_assignment_config_v1", Cached(ConfigA)),
                NewProcess(), Op("report_custom_id", ("custom_id", "player-42"), ("source", "login")),
                Op("add_custom_user_id", ("source", "device_unique_identifier"), ("id", "abc=")), Current(),
                Op("add_custom_user_id", ("source", "player"), ("id", "p,1 x")),
                Op("add_custom_user_id", ("source", "player"), ("id", "p,1 x")),
                Op("add_custom_user_id", ("source", ""), ("id", "x")),
                Op("report_custom_id", ("custom_id", "player-42"), ("source", "login")),
                Op("report_custom_id", ("custom_id", "player-42"), ("source", null)),
                Op("report_custom_id", ("custom_id", "  "), ("source", null)),
                Op("report_custom_id", ("custom_id", new string('a', 201)), ("source", null)),
                Op("report_custom_id", ("custom_id", new string('a', 200)), ("source", "é")),
                Advance(86400000), Tick(), NewProcess(), Current());

            S("client_managed",
                "Client-managed mode: nothing decided before the report, provider id reported later, mismatches rejected, day change.",
                metica,
                Seed("metica_assignment_user_id_v1", metica), Seed("metica_assignment_config_v1", Cached(ConfigA)),
                SetUtc("2026-10-16T23:50:00Z"), NewProcess(), Op("set_assignment_mode", ("mode", "client_managed")),
                Remote("success", ConfigB, null), Current(), Tag("LevelEnd"), Ads("started"), Ads("succeeded"),
                Op("report_client_assignment", ("group", "metica"), ("provider_user_id", null), ("experiment_id", "studio_test_1")),
                Advance(2500), Op("report_client_assignment", ("group", "metica"), ("provider_user_id", "metica-sdk-user-1"), ("experiment_id", "studio_test_1")),
                Op("report_client_assignment", ("group", "metica"), ("provider_user_id", null), ("experiment_id", "studio_test_1")),
                Op("report_client_assignment", ("group", "baseline"), ("provider_user_id", "x"), ("experiment_id", "studio_test_1")),
                Op("report_client_assignment", ("group", "metica"), ("provider_user_id", "metica-sdk-user-1"), ("experiment_id", null)),
                Op("set_assignment_mode", ("mode", "automatic")),
                Ads("succeeded", null, "TRIAL", false), Current(), Tag("LevelEnd"), Advance(1200000), Tick(),
                NewProcess(), Op("report_client_assignment", ("group", "baseline"), ("provider_user_id", "max-1"), ("experiment_id", null)),
                Current(), NewProcess(), Op("set_assignment_mode", ("mode", "client_managed")),
                Op("report_client_assignment", ("group", "unassigned"), ("provider_user_id", "x"), ("experiment_id", null)),
                Op("report_client_assignment", ("group", "baseline"), ("provider_user_id", ""), ("experiment_id", null)),
                Op("report_client_assignment", ("group", "baseline"), ("provider_user_id", "max-1"), ("experiment_id", null)),
                Ads("started"), Advance(31000), Tick());

            S("consent",
                "consent_status is persisted and sent with the value at send time; listeners get the value when the event is logged.",
                metica,
                Seed("metica_assignment_user_id_v1", metica), Seed("metica_assignment_config_v1", Cached(ConfigA)),
                Op("transport_auto_status", ("status", 503)), NewProcess(), Current(), Remote("fetch_failed", null, "offline"),
                Op("set_consent_status", ("status", "granted")), Op("transport_auto_status", ("status", 202)), Advance(600000),
                Op("flush"), NewProcess(), Current(), Op("set_consent_status", ("status", "denied")), Ads("skipped_low_memory"),
                Op("set_consent_status", ("status", "unknown")), NewProcess(), Current());

            S("ingest_retries_and_hosts",
                "Backoff with jitter 1.0, two unreachable sends move to the relay, relay 5xx moves back, 4xx drops, a stall moves at once, pause sends at once.",
                metica,
                Seed("metica_assignment_user_id_v1", metica), Seed("metica_assignment_config_v1", Cached(ConfigA)),
                Op("transport_auto_status", ("status", null)), NewProcess(), Current(), Op("fail"), Advance(1999), Tick(),
                Advance(1), Tick(), Op("fail"), Advance(4000), Tick(), Op("answer", ("status", 502)), Advance(8000), Tick(),
                Op("answer", ("status", 502)), Advance(16000), Tick(), Op("answer", ("status", 503)), Advance(32000), Tick(),
                Op("answer", ("status", 429)), Remote("fetch_failed", null, "offline"), Advance(64000), Tick(),
                Op("answer", ("status", 202)), Op("answer", ("status", 401)), Ads("started"), Ads("succeeded"),
                Op("fail", ("timed_out", true)), Advance(2000), Tick(), Op("answer", ("status", 500)), Op("pause"),
                Op("answer", ("status", 200)));

            S("queue_limits_and_batches",
                "Events before Initialize are queued; batches of at most 10; the queue keeps the newest 100.",
                metica,
                Seed("metica_assignment_user_id_v1", metica), Seed("metica_assignment_config_v1", Cached(ConfigA)),
                NewProcess(false), Current(), Op("add_custom_users", ("count", 12)), Remote("fetch_failed", null, "offline"),
                Op("transport_auto_status", ("status", null)), Init(), Op("answer", ("status", 202)),
                Op("answer", ("status", 202)), Op("transport_auto_status", ("status", 503)), Op("new_processes", ("count", 102)),
                Op("transport_auto_status", ("status", 202)), Op("clear_requests"), NewProcess(), Current());

            S("custom_domain_and_initialize",
                "Invalid custom domain throws and leaves the library uninitialised; a corrected call works; no relay for a custom domain.",
                metica,
                Seed("metica_assignment_user_id_v1", metica), NewProcess(false), Remote("fetch_failed", null, "offline"),
                Init("https://events.example.com/metica"), Init("api_customer.com"), Init(null, AppId, " "), Init(null, null, ApiKey),
                Init(" Events.Example.COM/ "), Init("other.example.com"), Op("transport_auto_status", ("status", null)),
                Current(), Op("fail", ("timed_out", true)), Advance(2000), Tick(), Op("fail"), Advance(4000), Tick(), Op("fail"),
                NewProcess(false), Op("transport_auto_status", ("status", 202)), Init("http://localhost:8080"),
                Remote("fetch_failed", null, "offline"), NewProcess(false), Init("api-global-gateway.prod-eu.metica.com"),
                Remote("fetch_failed", null, "offline"));

            S("old_queue_formats",
                "Queues stored by 0.1.0 (name and payload only) and 1.0.0 (with device fields) are sent; long strings are capped.",
                "user-0",
                Seed("metica_assignment_user_id_v1", "user-0"),
                Seed("metica_assignment_queue_v1",
                    "[{\"name\":\"upliftConfigFetch\",\"payload\":{\"rc_received\":false,\"fetch_status\":\"timeout\"," +
                    "\"fetch_latency_ms\":10000,\"session_id\":\"old\",\"activity_date_utc\":\"2026-10-15\"}}," +
                    "{\"name\":\"upliftConfigFetch\",\"payload\":{\"fetch_status\":\"fetch_failed\",\"error\":\"" + new string('e', 256) + "\"}}," +
                    "{\"name\":\"upliftConfigFetch\",\"payload\":{\"fetch_status\":\"success\",\"pct\":50.0,\"n\":1.5e3}," +
                    "\"id\":\"134e4d62-421c-437a-975d-b3b5545ddfbe\",\"time\":1792592101176,\"user\":\"u1\"," +
                    "\"env\":{\"appVersion\":\"1.0.34\",\"platform\":\"android\",\"deviceModel\":\"CPH2487\"}}," +
                    "{\"payload\":{}},\"junk\"]"),
                NewProcess());

            S("unreadable_store_values",
                "Unreadable cached config, enrolment records, custom ids and queue are ignored or reset.",
                metica,
                Seed("metica_assignment_user_id_v1", metica), Seed("metica_assignment_config_v1", "{garbage"),
                Seed("metica_assignment_v1", "{\"not\":\"a list\"}"), Seed("metica_assignment_custom_ids_v1", "[1]"),
                Seed("metica_assignment_queue_v1", "{\"x\":1}"), Seed("metica_assignment_consent_v1", "GRANTED"),
                NewProcess(), Current(), Remote("success", ConfigA, null), NewProcess(),
                Seed("metica_assignment_config_v1", Json.Write(new Dictionary<string, object> { { "value", "{\"experiment_id\":1}" } })),
                Current());

            S("enrolment_records",
                "isNewAssignment per experiment; at most 8 enrolment records are kept.",
                metica,
                Seed("metica_assignment_user_id_v1", metica), NewProcess(), Remote("success", ConfigA, null), Current(),
                NewProcess(), Current(), Op("experiments", ("count", 9)), NewProcess(), Remote("success", ConfigA, null), Current());

            S("not_sent_platform",
                "With no platform (Unity editor) events are logged and discarded instead of sent.",
                metica,
                Seed("metica_assignment_user_id_v1", metica), Seed("metica_assignment_config_v1", Cached(ConfigA)),
                NewProcess(true, true, null), Current(), Remote("fetch_failed", null, "offline"));

            S("app_version",
                "appVersion is read per process and kept with each queued event: an event queued by one build keeps " +
                "that version when the next build sends it; a null or empty version is left out (stored as null); a long one is capped.",
                metica,
                Seed("metica_assignment_user_id_v1", metica), Seed("metica_assignment_config_v1", Cached(ConfigA)),
                Op("transport_auto_status", ("status", null)), NewProcess(), Current(),
                Op("transport_auto_status", ("status", 202)), NewProcess(appVersion: "1.0.37"), Current(),
                NewProcess(appVersion: null), Remote("fetch_failed", null, "offline"),
                NewProcess(appVersion: ""), Remote("fetch_failed", null, "offline"),
                NewProcess(appVersion: new string('9', 300)), Remote("fetch_failed", null, "offline"),
                NewProcess(false, true, null, "2.0.0"), Remote("fetch_failed", null, "offline"),
                NewProcess(false, true, null, null), Remote("fetch_failed", null, "offline"));

            S("listener_add_remove",
                "A removed listener gets nothing; a new process has no listener unless one is added.",
                metica,
                Seed("metica_assignment_user_id_v1", metica), Seed("metica_assignment_config_v1", Cached(ConfigA)),
                NewProcess(), Op("remove_listener"), Current(), Op("add_listener"), Remote("fetch_failed", null, "offline"),
                Op("add_listener"), Ads("started"), Ads("succeeded"));

            foreach (JObject ramp in Program.RampInputs["scenarios"]) {
                list.Add(Run((string)ramp["name"], (string)ramp["description"], (string)ramp["user_id"],
                    (JArray)ramp["steps"]));
            }

            return new JObject {
                ["description"] = "End-to-end scenarios run against the Unity engine with fakes. See spec/README.md for the " +
                                  "step list, the fakes and the placeholder rules.",
                ["start_utc"] = "2026-10-16T10:00:00Z",
                ["app_id"] = AppId,
                ["api_key"] = ApiKey,
                ["scenarios"] = list
            };
        }

        // ---- runner ----

        private sealed class Recorder {
            public readonly JArray Events = new JArray();

            public void OnEvent(string name, IReadOnlyDictionary<string, object> payload) {
                var copy = new Dictionary<string, object>();
                foreach (KeyValuePair<string, object> p in payload) {
                    copy[p.Key] = p.Value;
                }
                Events.Add(new JObject { ["name"] = name, ["payload"] = JsonConvert.SerializeObject(copy, Formatting.None) });
            }
        }

        private static JObject Run(string name, string description, string userId, JArray steps) {
            var store = new FakeStore();
            var clock = new FakeClock { UtcNow = Start };
            var transport = new FakeTransport();
            var recorder = new Recorder();
            var results = new JArray();
            var logs = new JArray();
            Action<string, IReadOnlyDictionary<string, object>> listener = recorder.OnEvent;
            AssignmentLog.Handler = (type, message) => {
                if (type == LogType.Error || type == LogType.Warning) {
                    string level = "warning";
                    if (type == LogType.Error) {
                        level = "error";
                    }
                    logs.Add(new JObject { ["level"] = level, ["message"] = message });
                }
            };
            string platform = "android";
            string appVersion = AppVersion;
            int experimentCounter = 0;

            void NewProcessStep(bool initialize, bool listen) {
                ABAssignment.ResetForTests(store, clock, transport, platform, appVersion);
                if (listen) {
                    ABAssignment.EventLogged += listener;
                }
                if (initialize) {
                    ABAssignment.Initialize(new ABAssignmentOptions(AppId, ApiKey));
                }
            }

            for (int index = 0; index < steps.Count; index++) {
                var step = (JObject)steps[index];
                string op = (string)step["op"];
                object result = null;
                bool hasResult = false;
                switch (op) {
                    case "seed_store":
                        store.Values[(string)step["key"]] = (string)step["value"];
                        break;
                    case "new_process":
                        platform = (string)step["platform"];
                        appVersion = (string)step["app_version"];
                        NewProcessStep((bool)step["initialize"], (bool)step["listen"]);
                        break;
                    case "new_processes":
                        for (int i = 0; i < (int)step["count"]; i++) {
                            NewProcessStep(true, true);
                            _ = ABAssignment.Current;
                        }
                        break;
                    case "initialize":
                        hasResult = true;
                        try {
                            ABAssignment.Initialize(new ABAssignmentOptions((string)step["app_id"], (string)step["api_key"]) {
                                CustomDomain = (string)step["custom_domain"]
                            });
                            result = new Dictionary<string, object> { { "threw", false } };
                        } catch (ArgumentException e) {
                            result = new Dictionary<string, object> { { "threw", true }, { "message", e.Message } };
                        }
                        break;
                    case "user_id":
                        hasResult = true;
                        result = ABAssignment.UserId;
                        break;
                    case "current":
                        hasResult = true;
                        result = Describe(ABAssignment.Current);
                        break;
                    case "try_get_current":
                        hasResult = true;
                        ABAssignment.TryGetCurrent(out AssignmentResult peeked);
                        result = Describe(peeked);
                        break;
                    case "tag_placement":
                        hasResult = true;
                        result = ABAssignment.TagPlacement((string)step["placement"]);
                        break;
                    case "report_remote_config":
                        ABAssignment.ReportRemoteConfig(RemoteStatus((string)step["status"]), (string)step["value"], (string)step["error"]);
                        break;
                    case "report_ads_init":
                        ABAssignment.ReportAdsInit(Stage((string)step["stage"]), (string)step["error"],
                            (string)step["metica_internal_group"], (bool?)step["forced_holdout"]);
                        break;
                    case "set_consent_status":
                        ABAssignment.SetConsentStatus(Consent((string)step["status"]));
                        break;
                    case "add_custom_user_id":
                        ABAssignment.AddCustomUserId((string)step["source"], (string)step["id"]);
                        break;
                    case "add_custom_users":
                        for (int i = 0; i < (int)step["count"]; i++) {
                            ABAssignment.AddCustomUserId("login", "id-" + i);
                        }
                        break;
                    case "report_custom_id":
                        ABAssignment.ReportCustomId((string)step["custom_id"], (string)step["source"]);
                        break;
                    case "set_assignment_mode":
                        AssignmentMode mode = AssignmentMode.Automatic;
                        if ((string)step["mode"] == "client_managed") {
                            mode = AssignmentMode.ClientManaged;
                        }
                        ABAssignment.SetAssignmentMode(mode);
                        break;
                    case "report_client_assignment":
                        ABAssignment.ReportClientAssignment(GroupOf((string)step["group"]), (string)step["provider_user_id"],
                            (string)step["experiment_id"]);
                        break;
                    case "set_debug_override":
                        string g = (string)step["group"];
                        Group? debugOverride = null;
                        if (g != null) {
                            debugOverride = GroupOf(g);
                        }
                        ABAssignment.SetDebugOverride(debugOverride);
                        break;
                    case "experiments":
                        // A new session under each of count new experiments, each value reported before the group is needed.
                        for (int i = 0; i < (int)step["count"]; i++) {
                            experimentCounter++;
                            string id = "studio_mygame-202611" + experimentCounter.ToString("00", CultureInfo.InvariantCulture) + "-50";
                            NewProcessStep(true, true);
                            ABAssignment.ReportRemoteConfig(RemoteConfigStatus.Success, Config(id, "50", true), null);
                            _ = ABAssignment.Current;
                        }
                        break;
                    case "advance_ms":
                        long ms = (long)step["ms"];
                        clock.UtcNow = clock.UtcNow.AddMilliseconds(ms);
                        clock.ElapsedMilliseconds += ms;
                        break;
                    case "set_utc":
                        DateTime target = DateTime.Parse((string)step["utc"], CultureInfo.InvariantCulture,
                            DateTimeStyles.AdjustToUniversal | DateTimeStyles.AssumeUniversal);
                        clock.ElapsedMilliseconds += (long)(target - clock.UtcNow).TotalMilliseconds;
                        clock.UtcNow = target;
                        break;
                    case "tick":
                        ABAssignment.Tick();
                        break;
                    case "resume":
                        ABAssignment.OnApplicationResumed();
                        break;
                    case "pause":
                        ABAssignment.OnApplicationPaused();
                        break;
                    case "flush":
                        ABAssignment.FlushEvents();
                        break;
                    case "transport_auto_status":
                        transport.AutoStatus = (long?)step["status"];
                        break;
                    case "answer":
                        transport.Requests[transport.Requests.Count - 1].Complete(new IngestResponse { Status = (long)step["status"] });
                        break;
                    case "fail":
                        bool timedOut = step["timed_out"] != null && (bool)step["timed_out"];
                        transport.Requests[transport.Requests.Count - 1].Complete(
                            new IngestResponse { Error = "network down", TimedOut = timedOut });
                        break;
                    case "clear_requests":
                        transport.Requests.Clear();
                        break;
                    case "add_listener":
                        ABAssignment.EventLogged += listener;
                        break;
                    case "remove_listener":
                        ABAssignment.EventLogged -= listener;
                        break;
                    default:
                        throw new ArgumentException("unknown op " + op);
                }
                if (hasResult) {
                    results.Add(new JObject { ["step"] = index, ["value"] = JsonConvert.SerializeObject(result, Formatting.None) });
                }
            }

            var requests = new JArray();
            foreach (FakeRequest r in transport.Requests) {
                requests.Add(new JObject { ["url"] = r.Url, ["api_key"] = r.ApiKey, ["body"] = r.Body });
            }
            var storeOut = new JObject();
            foreach (string key in store.Values.Keys.OrderBy(k => k, StringComparer.Ordinal)) {
                storeOut[key] = store.Values[key];
            }
            var expected = new JObject {
                ["events"] = recorder.Events,
                ["requests"] = requests,
                ["results"] = results,
                ["logs"] = logs,
                ["store"] = storeOut
            };
            Placeholders.Apply(expected, userId);
            AssignmentLog.Handler = (t, m) => { };
            return new JObject {
                ["name"] = name,
                ["description"] = description,
                ["user_id"] = userId,
                ["steps"] = steps,
                ["expected"] = expected
            };
        }

        private static Dictionary<string, object> Describe(AssignmentResult r) {
            if (r == null) {
                return null;
            }
            return new Dictionary<string, object> {
                { "group", Labels.For(r.Group) },
                { "label", r.Label },
                { "run_metica", r.RunMetica },
                { "enabled", r.Enabled },
                { "experiment_id", r.ExperimentId },
                { "metica_percentage_bp", r.MeticaPercentageBasisPoints },
                { "bucket", r.Bucket },
                { "user_id", r.UserId },
                { "session_id", r.SessionId },
                { "config_source", r.ConfigSource },
                { "is_new_assignment", r.IsNewAssignment }
            };
        }

        private static RemoteConfigStatus RemoteStatus(string s) {
            switch (s) {
                case "success": return RemoteConfigStatus.Success;
                case "fetch_failed": return RemoteConfigStatus.FetchFailed;
                case "activation_failed": return RemoteConfigStatus.ActivationFailed;
                default: throw new ArgumentException(s);
            }
        }

        private static AdsInitStage Stage(string s) {
            switch (s) {
                case "started": return AdsInitStage.Started;
                case "succeeded": return AdsInitStage.Succeeded;
                case "failed": return AdsInitStage.Failed;
                case "skipped_low_memory": return AdsInitStage.SkippedLowMemory;
                default: throw new ArgumentException(s);
            }
        }

        private static ConsentStatus Consent(string s) {
            switch (s) {
                case "unknown": return ConsentStatus.Unknown;
                case "granted": return ConsentStatus.Granted;
                case "denied": return ConsentStatus.Denied;
                default: throw new ArgumentException(s);
            }
        }

        private static Group GroupOf(string s) {
            switch (s) {
                case "unassigned": return Group.Unassigned;
                case "metica": return Group.Metica;
                case "baseline": return Group.Baseline;
                default: throw new ArgumentException(s);
            }
        }
    }

    /// <summary>
    /// Replaces random ids with placeholders, in this order: events (payload), requests (url, then body), results,
    /// logs (message), store values (by key, ordinal). Each string is scanned left to right. A UUID in "D" form becomes
    /// {uuid:N} and any other run of exactly 32 lowercase hex digits except the scenario's user id becomes {hex:N}, N
    /// counting distinct values from 1 in order of first appearance.
    /// </summary>
    internal static class Placeholders {
        private static readonly Regex Pattern = new Regex(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}|(?<![0-9a-f])[0-9a-f]{32}(?![0-9a-f])",
            RegexOptions.CultureInvariant);

        public static void Apply(JObject expected, string userId) {
            var map = new Dictionary<string, string>();
            int uuids = 0;
            int hexes = 0;
            string Replace(string s) {
                if (s == null) {
                    return null;
                }
                return Pattern.Replace(s, m => {
                    if (m.Value == userId) {
                        return m.Value;
                    }
                    if (!map.TryGetValue(m.Value, out string placeholder)) {
                        if (m.Value.Length == 36) {
                            placeholder = "{uuid:" + (++uuids) + "}";
                        } else {
                            placeholder = "{hex:" + (++hexes) + "}";
                        }
                        map[m.Value] = placeholder;
                    }
                    return placeholder;
                });
            }
            foreach (JObject e in (JArray)expected["events"]) {
                e["payload"] = Replace((string)e["payload"]);
            }
            foreach (JObject r in (JArray)expected["requests"]) {
                r["url"] = Replace((string)r["url"]);
                r["body"] = Replace((string)r["body"]);
            }
            foreach (JObject r in (JArray)expected["results"]) {
                r["value"] = Replace((string)r["value"]);
            }
            foreach (JObject l in (JArray)expected["logs"]) {
                l["message"] = Replace((string)l["message"]);
            }
            var store = (JObject)expected["store"];
            foreach (JProperty p in store.Properties().ToList()) {
                store[p.Name] = Replace((string)p.Value);
            }
        }
    }
}
