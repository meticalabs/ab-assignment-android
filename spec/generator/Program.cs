// Generates the golden vectors (spec/golden-vectors) from the Unity package runtime, compiled unchanged.
// Built and run on the editor's Mono by spec/generate.sh; see spec/GENERATING.md.
using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using UnityEngine;

namespace AB.Assignment.VectorGen {
    internal static class Program {
        private static string Source;
        internal static JObject RampInputs;

        private static int Main(string[] args) {
            CultureInfo.DefaultThreadCurrentCulture = CultureInfo.InvariantCulture;
            Thread.CurrentThread.CurrentCulture = CultureInfo.InvariantCulture;
            if (args.Length != 4) {
                Console.Error.WriteLine("usage: VectorGen <output directory> <unity commit> <inputs-ramp.json> <unity editor version>");
                return 2;
            }
            string dir = args[0];
            Source = "ab-assignment-unity " + args[1] + " (Packages/com.abassignment.unity/Runtime), Mono of Unity " + args[3] +
                     ", Json.NET 13.0.2";
            RampInputs = JObject.Parse(File.ReadAllText(args[2]));
            Directory.CreateDirectory(dir);
            Write(dir, "bucketing.json", Bucketing());
            Write(dir, "config.json", Config());
            Write(dir, "custom-domain.json", CustomDomains());
            Write(dir, "event-validation.json", EventValidationVectors());
            Write(dir, "json.json", JsonVectors());
            Write(dir, "payloads.json", Payloads());
            Write(dir, "scenarios.json", Scenarios.All());
            return 0;
        }

        private static void Write(string dir, string name, JObject content) {
            var root = new JObject {
                ["source"] = Source,
                ["generated_by"] = "spec/generate.sh (see spec/GENERATING.md)"
            };
            foreach (var p in content.Properties()) {
                root[p.Name] = p.Value;
            }
            var sb = new StringBuilder();
            using (var sw = new StringWriter(sb))
            using (var writer = new JsonTextWriter(sw) {
                Formatting = Formatting.Indented,
                Indentation = 2,
                StringEscapeHandling = StringEscapeHandling.EscapeNonAscii
            }) {
                root.WriteTo(writer);
            }
            sb.Append('\n');
            File.WriteAllText(Path.Combine(dir, name), sb.ToString().Replace("\r\n", "\n"), new UTF8Encoding(false));
            int count = 0;
            foreach (var p in content.Properties()) {
                if (p.Value is JArray a) {
                    count += a.Count;
                }
            }
            Console.WriteLine(name + ": " + count + " cases");
        }

        // ---- bucketing ----

        private static JObject Bucketing() {
            var cases = new JArray();
            void Add(string experimentId, string userId, int percentageBp, string note) {
                int bucket = AB.Assignment.Bucketing.Bucket(experimentId, userId);
                Group group = AB.Assignment.Bucketing.GroupFor(bucket, percentageBp);
                var c = new JObject {
                    ["experiment_id"] = experimentId,
                    ["user_id"] = userId,
                    ["bucket"] = bucket,
                    ["metica_percentage_bp"] = percentageBp,
                    ["group"] = Labels.For(group)
                };
                if (note != null) {
                    c["note"] = note;
                }
                cases.Add(c);
            }
            // The package README's published vectors.
            Add("studio_mygame-20261016-50", "user-0", 5000, "published");
            Add("studio_mygame-20261016-50", "user-1", 5000, "published");
            Add("studio_mygame-20261016-50", "user-2", 5000, "published");
            Add("studio_mygame-20261016-50", "6c0f2b0e9d6a4f7f8a0c1d2e3f405162", 5000, "published");
            Add("studio_mygame-20261016-12.5", "user-0", 1250, "published");
            Add("studio_mygame-20261016-12.5", "user-1", 1250, "published");
            Add("studio_mygame-20261016-12.5", "6c0f2b0e9d6a4f7f8a0c1d2e3f405162", 1250, "published");
            Add("studio_mygame-20261016-90", "user-0", 9000, "published");
            Add("studio_mygame-20261016-90", "user-2", 9000, "published");
            Add("studio_mygame-20261016-90", "6c0f2b0e9d6a4f7f8a0c1d2e3f405162", 9000, "published");
            // Generated-style ids and other experiments.
            string[] experiments = {
                "studio_mygame-20261016-50", "com.studio.mygame-20261020-0.05", "g-20261016-0", "g-20261016-100",
                "a.b_c-20240229-33.33"
            };
            string[] users = {
                "", "0", "00000000000000000000000000000000", "ffffffffffffffffffffffffffffffff",
                "18e09451d68345aeacfe1f44cfdbb6e1", "player:42", " leading space", "trailing space ",
                "UPPER-case", "\u00e9t\u00e9", "\u65e5\u672c\u8a9e", "emoji-\ud83d\ude00", "tab\there", "new\nline",
                "quote\"back\\slash", "\u0000nul"
            };
            int[] percentages = { 5000, 5, 0, 10000, 3333 };
            for (int e = 0; e < experiments.Length; e++) {
                foreach (string user in users) {
                    Add(experiments[e], user, percentages[e], null);
                }
            }
            // Ids that are not valid experiment ids still hash the same way.
            Add("", "", 5000, "empty experiment and user");
            Add("x", "user-0", 5000, null);
            Add("lone-surrogate-\ud800", "user-0", 5000, "a lone surrogate is UTF-8 encoded as EF BF BD");
            // Buckets at the split boundaries.
            void Boundary(string experimentId, int percentageBp, int wantedBucket) {
                for (int i = 0; i < 2000000; i++) {
                    string user = "user-" + i;
                    if (AB.Assignment.Bucketing.Bucket(experimentId, user) == wantedBucket) {
                        Add(experimentId, user, percentageBp, "bucket " + wantedBucket + " at " + percentageBp + " bp");
                        return;
                    }
                }
                throw new InvalidOperationException("no user for bucket " + wantedBucket);
            }
            Boundary("studio_mygame-20261016-50", 5000, 4999);
            Boundary("studio_mygame-20261016-50", 5000, 5000);
            Boundary("studio_mygame-20261016-12.5", 1250, 1249);
            Boundary("studio_mygame-20261016-12.5", 1250, 1250);
            Boundary("studio_mygame-20261016-50", 5000, 0);
            Boundary("studio_mygame-20261016-50", 5000, 9999);
            return new JObject {
                ["description"] = "bucket = uint64_be(SHA256(UTF8(experiment_id + \":\" + user_id))[0..8]) % 10000; " +
                                  "group = bucket < metica_percentage_bp ? metica : baseline",
                ["cases"] = cases
            };
        }

        // ---- config ----

        private static JObject Config() {
            const string game = "studio_mygame-20261016-";
            string C(string id, string percentage, string enabled = "true") {
                return "{\"experiment_id\":\"" + id + "\",\"metica_percentage\":" + percentage + ",\"enabled\":" + enabled + "}";
            }
            var values = new List<string> {
                // Valid (ConfigTests.AcceptsValidExperimentIds and others).
                C(game + "50", "50"), C(game + "0", "0"), C(game + "100", "100"), C(game + "12.5", "12.5"),
                C(game + "0.05", "0.05"), C("com.studio.mygame-20261016-50", "50"), C(game + "50", "50", "false"),
                C(game + "50", "50.00"), C(game + "50", "5e1"), C(game + "50", "5E+1"), C(game + "50", "500e-1"),
                C(game + "0", "-0"), C(game + "0", "0.0"), C(game + "0", "0e5"), C(game + "99.99", "99.99"),
                C(game + "0.01", "0.01"), C(game + "33.33", "33.33"), C(game + "1", "1.000000000000000000000000000"),
                C(new string('a', 64) + "-20261016-0.05", "0.05"), C("a-20240229-50", "50"), C("a-00010101-50", "50"),
                C("a-99991231-50", "50"),
                "{\"experiment_id\":\"" + game + "50\",\"metica_percentage\":50,\"enabled\":false," +
                "\"future_field\":{\"nested\":[1,2,{\"x\":null}]},\"other\":\"x\"}",
                " \t\n{\"enabled\":true,\"metica_percentage\":50,\"experiment_id\":\"" + game + "50\"}\r\n",
                // Invalid experiment ids (ConfigTests.RejectsInvalidExperimentIds).
                C("Com.studio.mygame-20261016-50", "50"), C("com-studio-20261016-50", "50"), C(game + "050", "50"),
                C(game + "50.0", "50"), C(game + "12.50", "12.5"), C(game + "100.5", "100"),
                C("studio_mygame-20261332-50", "50"), C("studio_mygame-20260230-50", "50"), C(game + "50", "90"),
                C("studio_mygame_2026_10", "50"), C("studio_game_2026_10", "50"), C("", "50"),
                C(new string('a', 65) + "-20261016-50", "50"), C(game + "50\\n", "50"), C("a-20230229-50", "50"),
                C("a-00000101-50", "50"), C("a-20261016-101", "101"), C("a-2026101-50", "50"), C(game + "-1", "-1"),
                C(game + "5e1", "50"), C(game + "\\u0035\\u0030", "50"),
                // Invalid values (ConfigTests.RejectsInvalidValues).
                "{\"metica_percentage\":50,\"enabled\":true}",
                "{\"experiment_id\":\"" + game + "50\",\"enabled\":true}",
                "{\"experiment_id\":\"" + game + "50\",\"metica_percentage\":50}",
                "{\"experiment_id\":50,\"metica_percentage\":50,\"enabled\":true}",
                "{\"experiment_id\":null,\"metica_percentage\":50,\"enabled\":true}",
                "{\"experiment_id\":\"" + game + "50\",\"metica_percentage\":\"50\",\"enabled\":true}",
                "{\"experiment_id\":\"" + game + "50\",\"metica_percentage\":null,\"enabled\":true}",
                "{\"experiment_id\":\"" + game + "50\",\"metica_percentage\":50,\"enabled\":\"true\"}",
                "{\"experiment_id\":\"" + game + "50\",\"metica_percentage\":50,\"enabled\":1}",
                C(game + "100", "100.5"), C(game + "0", "-1"), C(game + "12.5", "12.501"), C(game + "0", "-0.001"),
                C(game + "50", "50.001"), C(game + "50", "1e30"), C(game + "50", "1e400"), C(game + "0", "1e-30"),
                C(game + "0", "4e-29"), C(game + "0", "5e-29"), C(game + "0", "6e-29"),
                C(game + "12.5", "12.5000000000000000000000000001"), C(game + "12.5", "12.500000000000000000000000001"),
                C(game + "12.5", "12.50000000000000000000000001"),
                C(game + "50", "79228162514264337593543950335"), C(game + "50", "79228162514264337593543950336"),
                "{\"experiment_id\":\"" + game + "50\",\"experiment_id\":\"" + game + "50\",\"metica_percentage\":50,\"enabled\":true}",
                "[1,2]", "\"string\"", "50", "null", "true", "{\"experiment_id\":",
                "{\"experiment_id\":\"" + game + "50\",\"metica_percentage\":50,\"enabled\":true} x",
                "", "{", "{}", "{\"a\":01}", "{\"a\":1.}", "{\"a\":.5}", "{\"a\":-}", "{\"a\":+1}", "{\"a\":1e}",
                "{\"a\":tru}", "{\"a\":nul}", "{\"a\" 1}", "{\"a\":1,}", "{,}", "{\"a\":\"\\x\"}", "{\"a\":\"\\u12\"}",
                "{\"a\":\"\\u12g4\"}", "{\"a\":\"line\nbreak\"}", "{\"a\":\"unterminated", "{a:1}", "[1,]",
                "{\"a\":[1 2]}", "\u00a0{}", "{\"a\":1}\u00a0",
                new string('[', 64) + new string(']', 64), new string('[', 65) + new string(']', 65)
            };
            var allValues = new List<string>(values.Take(70));
            allValues.AddRange(RampInputs["config_values_after_70"].Select(v => (string)v));
            allValues.AddRange(values.Skip(70));
            var cases = new JArray();
            foreach (string value in allValues) {
                bool ok = AssignmentConfig.TryParse(value, out AssignmentConfig config, out string error);
                var c = new JObject { ["value"] = value, ["valid"] = ok };
                if (ok) {
                    c["experiment_id"] = config.ExperimentId;
                    c["bucketing_experiment_id"] = config.BucketingExperimentId;
                    c["metica_percentage_bp"] = config.MeticaPercentageBasisPoints;
                    c["enabled"] = config.Enabled;
                } else {
                    c["error"] = error;
                }
                cases.Add(c);
            }
            bool nullOk = AssignmentConfig.TryParse(null, out _, out string nullError);
            cases.Add(new JObject { ["value"] = null, ["valid"] = nullOk, ["error"] = nullError });
            return new JObject {
                ["description"] = "AssignmentConfig.TryParse (ABAssignment.IsValidConfig): value -> valid with the parsed " +
                                  "fields, or invalid with the exact error string",
                ["cases"] = cases
            };
        }

        // ---- custom domain ----

        private static JObject CustomDomains() {
            string[] inputs = {
                // CustomDomainTests: accepted.
                "api.customer.com", "https://api.customer.com", "http://api.customer.com", "api.customer.com:8080",
                "http://localhost:8080", "api.customer.com:", "http://api.customer.com:", "https://api.customer.com/",
                " API.CUSTOMER.COM ", "HTTPS://API.Customer.COM", "api.customer.com.", "  api.customer.com \n",
                "127.0.0.1", "012.1.1.1", "127.1", "http://localhost:3000", "API.Metica.COM.", "https://api.metica.com/",
                "api.metica.com:8443", "https://api.customer.com:8080", "https://api.customer.com:8080/",
                "api.customer.com:0080", "api.customer.com:65535", "api.customer.com:1", "a", "a-b.c-d",
                "xn--bcher-kva.example", "https://api.customer.com.:443",
                // CustomDomainTests: rejected.
                "", "   ", "api customer.com", "https://api.customer.com/metica", "https://api.customer.com?env=test",
                "https://api.customer.com#frag", "https://user:pass@api.customer.com", "ftp://api.customer.com",
                "file://api.customer.com", "https://", "api.customer.com:0", "api.customer.com:99999",
                "api.customer.com:65536", "api_customer.com", "api.customer.com?", "api.customer.com#",
                ".api.customer.com", "..api.customer.com", "api..customer.com", "api.customer..com",
                "@api.customer.com", "https://@api.customer.com", "api.customer.com/.", "api.customer.com/..",
                "api.customer.com/./", "api.customer.com/%2e",
                // UrlInjectionPayloadsAreRejected.
                "user:pass@evil.example.com", "api.metica.com@evil.example.com", "api.metica.com\\@evil.example.com",
                "//evil.example.com", "api.metica.com/evil", "api.metica.com/../../admin",
                "api.metica.com/smartfloors/v1/apps/other/init", "api.metica.com%2F..%2Fadmin",
                "api.metica.com%00.evil.example.com", "api.metica.com?appId=attacker", "api.metica.com#@evil.example.com",
                "api.metica.com\r\nHost: evil.example.com", "api.metica.com\nX-Injected: 1", "\u0430pi.metica.com",
                "api.metica\u3002com", "javascript:alert(1)", "file:///etc/passwd", "data:text/html,<script>alert(1)</script>",
                // More edges.
                "api.customer.com:abc", "api.customer.com:-1", "[::1]", "https://[::1]:8080", "api.customer.com:8080:90",
                "https:///api.customer.com", "HTTP://API.CUSTOMER.COM:80", "api.customer.com\u00a0", "\u2003api.customer.com",
                "api.customer.com\t", "api.\tcustomer.com", "https://api.customer.com/?", "https://api.customer.com/#",
                "a@b@c.com", "1http://x.com", "ht%tp://x.com", "api.customer.com:99999999999999999999"
            };
            var cases = new JArray();
            foreach (string input in inputs.Concat(RampInputs["custom_domain_inputs"].Select(v => (string)v))) {
                var c = new JObject { ["input"] = input };
                try {
                    c["base_url"] = CustomDomainValidator.Normalize(input);
                } catch (ArgumentException e) {
                    c["error"] = e.Message;
                }
                cases.Add(c);
            }
            var resolve = new JArray();
            foreach (string input in new[] { null, "", " \t", "\t\n", "API.customer.com", "api.customer.com/path",
                         "api-global-gateway.prod-eu.metica.com" }) {
                var c = new JObject { ["input"] = input };
                try {
                    c["base_url"] = CustomDomainValidator.ResolveBaseUrl(input, MeticaIngestEventSender.ProductionBaseUrl);
                } catch (ArgumentException e) {
                    c["error"] = e.Message;
                }
                resolve.Add(c);
            }
            return new JObject {
                ["description"] = "CustomDomainValidator.Normalize(input) -> base_url, or the exact ArgumentException message " +
                                  "in error. resolve: ResolveBaseUrl(input, production) where null/blank gives production.",
                ["cases"] = cases,
                ["resolve"] = resolve
            };
        }

        // ---- event validation ----

        // A payload value with its type: s string, b bool, i int, l long, d double (as text, so NaN and Infinity fit),
        // n null, o object, a array.
        private static object Typed(JArray v) {
            string type = (string)v[1];
            switch (type) {
                case "s": return (string)v[2];
                case "b": return (bool)v[2];
                case "i": return (int)v[2];
                case "l": return (long)v[2];
                case "d": return double.Parse((string)v[2], System.Globalization.CultureInfo.InvariantCulture);
                case "n": return null;
                case "o": return new Dictionary<string, object>();
                case "a": return new List<object>();
                default: throw new ArgumentException(type);
            }
        }

        private static Dictionary<string, object> Payload(JArray entries) {
            var payload = new Dictionary<string, object>();
            foreach (JArray e in entries) {
                payload[(string)e[0]] = Typed(e);
            }
            return payload;
        }

        private static JArray E(params object[][] entries) {
            var a = new JArray();
            foreach (object[] e in entries) {
                var item = new JArray(e[0], e[1]);
                if (e.Length > 2) {
                    if (e[2] == null) {
                        item.Add(JValue.CreateNull());
                    } else {
                        item.Add(JToken.FromObject(e[2]));
                    }
                }
                a.Add(item);
            }
            return a;
        }

        private static JObject EventValidationVectors() {
            var validate = new JArray();
            void V(string eventType, JArray payload, int reserved) {
                Dictionary<string, object> p = null;
                if (payload != null) {
                    p = Payload(payload);
                }
                bool ok = EventValidation.TryValidate(eventType, p, reserved, out string error);
                var c = new JObject { ["event_type"] = eventType, ["payload"] = payload, ["reserved_keys"] = reserved, ["valid"] = ok };
                if (!ok) {
                    c["error"] = error;
                }
                validate.Add(c);
            }
            var empty = new JArray();
            foreach (string name in new[] { "upliftAssignment", "upliftAdsInit", "upliftConfigFetch", "upliftCustomIdMapping",
                         "a", "aB", "aBC", "abcDef", "uplift_assignment", "UpliftAssignment", "uplift2", "", "uplift Assignment",
                         "upliftAssignment\n", "\u00e9v\u00e9nement", "upliftAssignment-" }) {
                V(name, empty, 1);
            }
            V(null, empty, 1);
            V("upliftAssignment", null, 1);
            V("upliftAssignment", E(new object[] { "s", "s", "x" }, new object[] { "b", "b", true }, new object[] { "l", "l", 1L },
                new object[] { "d", "d", "1.5" }, new object[] { "n", "n" }, new object[] { "i", "i", 7 }), 1);
            V("upliftAssignment", E(new object[] { "o", "o" }), 1);
            V("upliftAssignment", E(new object[] { "a", "a" }), 1);
            V("upliftAssignment", E(new object[] { "d", "d", "NaN" }), 1);
            V("upliftAssignment", E(new object[] { "d", "d", "Infinity" }), 1);
            V("upliftAssignment", E(new object[] { "d", "d", "-Infinity" }), 1);
            V("upliftAssignment", E(new object[] { "", "s", "x" }), 1);
            var many = new List<object[]>();
            for (int i = 0; i < 99; i++) {
                many.Add(new object[] { "k" + i, "i", i });
            }
            V("upliftAssignment", E(many.ToArray()), 1);
            many.Add(new object[] { "k99", "i", 99 });
            V("upliftAssignment", E(many.ToArray()), 1);
            V("upliftAssignment", E(many.ToArray()), 0);

            var cap = new JArray();
            foreach (string s in new[] { null, "", "short", new string('a', 199), new string('a', 200), new string('a', 201),
                         new string('a', 300), new string('\u00e9', 250), "x" + new string('\ud83d', 1) + new string('a', 250),
                         new string('a', 185) + "\ud83d\ude00" + new string('b', 50) }) {
                cap.Add(new JObject { ["input"] = s, ["output"] = EventValidation.Cap(s) });
            }
            return new JObject {
                ["description"] = "EventValidation.TryValidate(event_type, payload, reserved_keys) and Cap(input). " +
                                  "Payload entries are [key, type, value] with type s string, b bool, i int, l long, " +
                                  "d double (value as text), n null, o empty object, a empty array. The error text names " +
                                  "the .NET type of a rejected value (Dictionary`2, List`1, Double); ports name their own " +
                                  "type there, so only the part before 'has unsupported type' is compared for those.",
                ["validate"] = validate,
                ["cap"] = cap
            };
        }

        // ---- JSON ----

        private static JObject JsonVectors() {
            var parse = new JArray();
            foreach (string text in new[] {
                         "{}", "[]", "0", "-0", "1.5", "1e5", "1E-5", "-12.50e+2", "\"\"", "\"a\\/b\"", "\"\\b\\f\\n\\r\\t\"",
                         "\"\\u00e9\\uD83D\\uDE00\"", "\"\\ud800\"", "true", "false", "null", " \t\r\n1 ", "{\"a\":{\"b\":[1,{\"c\":null}]}}",
                         "{\"b\":1,\"a\":2}", "{\"a\":1,\"a\":2}", "", " ", "x", "01", "1.", ".1", "-", "--1", "1e", "1e+", "+1",
                         "tru", "nulL", "[1,]", "[,1]", "{\"a\"}", "{\"a\":}", "{\"a\":1 \"b\":2}", "\"abc", "\"a\\", "\"\\q\"",
                         "\"\\u00\"", "\"\\u00zz\"", "\"\\u+0ab\"", "\"\t\"", "[1] [2]", "\u00a01", "1\u00a0",
                         new string('[', 64) + new string(']', 64), new string('[', 65) + new string(']', 65),
                         new string('{', 1) + "\"a\":" + new string('[', 64) + new string(']', 64) + "}"
                     }) {
                bool ok = Json.TryParse(text, out object value, out string error);
                var c = new JObject { ["text"] = text, ["valid"] = ok };
                if (ok) {
                    c["write"] = Json.Write(value);
                } else {
                    c["error"] = error;
                }
                parse.Add(c);
            }
            parse.Add(new JObject { ["text"] = null, ["valid"] = Json.TryParse(null, out _, out string nullError), ["error"] = nullError });

            var doubles = new JArray();
            foreach (string d in new[] { "0", "-0", "1", "-1", "0.5", "50", "12.5", "12.34", "0.05", "99.99", "100", "0.1", "0.3",
                         "0.30000000000000004", "1e14", "1e15", "123456789012345.6", "1234567890123456", "1e16", "1e21",
                         "1e-4", "1e-5", "0.00012345", "0.000012345", "1.7976931348623157e308", "5e-324",
                         "2.2250738585072014e-308", "9007199254740993", "4.35", "33.33", "1e100", "1.5e-7", "123.456e10",
                         "1e17", "1.5e17", "12345678901234567", "1e18", "1e19", "1e20", "9.999999999999999e16",
                         "0.00009999", "1.0000000000000002", "-1e17", "-0.00001" }) {
                double value = double.Parse(d, System.Globalization.CultureInfo.InvariantCulture);
                doubles.Add(new JObject {
                    ["input"] = d,
                    ["json_write"] = Json.Write(value),
                    ["newtonsoft"] = JsonConvert.SerializeObject(value, Formatting.None)
                });
            }

            var strings = new JArray();
            var sbAll = new StringBuilder();
            for (int c = 0; c < 0x22; c++) {
                sbAll.Append((char)c);
            }
            foreach (string s in new[] { "plain", "quote\"back\\slash/", sbAll.ToString(), "\u007f\u0080\u0085\u00a0\u2028\u2029\ufeff",
                         "\u00e9\u65e5\ud83d\ude00", "\ud800", "<>&'" }) {
                strings.Add(new JObject {
                    ["input"] = s,
                    ["json_write"] = Json.Write(s),
                    ["newtonsoft"] = JsonConvert.SerializeObject(s, Formatting.None)
                });
            }

            var numbers = new JArray();
            foreach (string raw in new[] { "0", "-0", "42", "-42", "9223372036854775807", "9223372036854775808",
                         "-9223372036854775808", "-9223372036854775809", "1.0", "1e3", "1E3", "12.5", "1e400", "-1e400", "1e-400" }) {
                object value = new JsonNumber(raw).ToLongOrDouble();
                var c = new JObject { ["raw"] = raw };
                if (value == null) {
                    c["type"] = "out_of_range";
                } else if (value is long l) {
                    c["type"] = "long";
                    c["value"] = l.ToString(System.Globalization.CultureInfo.InvariantCulture);
                } else {
                    double d = (double)value;
                    c["type"] = "double";
                    c["value"] = d.ToString("R", System.Globalization.CultureInfo.InvariantCulture);
                }
                numbers.Add(c);
            }
            return new JObject {
                ["description"] = "Json.cs: parse (TryParse -> Write of the parsed value, or the exact error), double and " +
                                  "string formatting by Json.Write (persisted values) and by Json.NET (request bodies), " +
                                  "and JsonNumber.ToLongOrDouble.",
                ["parse"] = parse,
                ["doubles"] = doubles,
                ["strings"] = strings,
                ["numbers"] = numbers
            };
        }

        // ---- payloads: request bodies, URLs, encodings, backoff ----

        private static JObject Payloads() {
            var bodies = new JArray();
            void Body(string name, string appId, string platform, string consent, params QueuedEvent[] events) {
                string body = MeticaIngestEventSender.BuildBody(events.ToList(), appId, platform, consent);
                var input = new JArray();
                foreach (QueuedEvent e in events) {
                    input.Add(new JObject {
                        ["name"] = e.Name,
                        ["event_id"] = e.EventId,
                        ["event_time_ms"] = e.EventTimeMs,
                        ["user_id"] = e.UserId,
                        ["app_version"] = e.AppVersion,
                        ["payload"] = TypedEntries(e.Payload)
                    });
                }
                bodies.Add(new JObject {
                    ["name"] = name, ["app_id"] = appId, ["platform"] = platform, ["consent_status"] = consent,
                    ["events"] = input, ["body"] = body
                });
            }
            QueuedEvent Q(string name, string id, long time, string user, Dictionary<string, object> payload,
                string appVersion = null) {
                return new QueuedEvent {
                    Name = name, EventId = id, EventTimeMs = time, UserId = user, AppVersion = appVersion, Payload = payload
                };
            }
            // IngestTests.BodyHasOnlyTheMinimalFields.
            Body("unity golden body", "test-app-id", "android", "granted", Q("upliftAssignment",
                "134e4d62-421c-437a-975d-b3b5545ddfbe", 1792592101176L, "6c0f2b0e9d6a4f7f8a0c1d2e3f405162",
                new Dictionary<string, object> {
                    { "experiment_id", "studio_mygame-20261016-50" }, { "group", "metica" }, { "metica_route", true },
                    { "metica_percentage", 50.0 }, { "config_source", "remote_this_session" },
                    { "session_id", "18e09451d68345aeacfe1f44cfdbb6e1" }, { "activity_date_utc", "2026-10-21" },
                    { "fetch_latency_ms", 812L }, { "error", null }
                }, "1.0.36"));
            Body("two events, escapes and numbers", "my\"app", "android", "unknown",
                Q("upliftConfigFetch", "00000000-0000-4000-8000-000000000001", 0L, "u1", new Dictionary<string, object> {
                    { "rc_received", false }, { "fetch_status", "timeout" }, { "fetch_latency_ms", 10000L },
                    { "error", "line\nbreak\ttab\u0001\u001f\"q\"\\ \u2028\u2029\u0085 \u00e9\ud83d\ude00 </script>" }
                }, "2.0 \"beta\" \u00e9\ud83d\ude00"),
                Q("upliftAdsInit", "00000000-0000-4000-8000-000000000002", -1L, "u1", new Dictionary<string, object> {
                    { "elapsed_ms", 0L }, { "metica_percentage", 12.34 }, { "small", 0.0001 }, { "tiny", 1e-7 },
                    { "big", 1e21 }, { "neg", -2.5 }, { "int", 3 }, { "max", long.MaxValue }, { "min", long.MinValue }
                }));
            Body("empty payload, null platform", "a", null, "denied",
                Q("upliftAssignment", "00000000-0000-4000-8000-000000000003", 1L, "", new Dictionary<string, object>()));

            var encode = new JArray();
            foreach (string s in new[] { " a b*-_.~/\u00e9 ", "testApp", "6c0f2b0e9d6a4f7f8a0c1d2e3f405162", "", null, "a+b=c&d?e#f",
                         "\u65e5\u672c", "\ud83d\ude00", "\ud800", "\u00a0x\u00a0", "\tx\n", "%41", "A-Z_a.z*0~9!'()" }) {
                encode.Add(new JObject { ["input"] = s, ["output"] = MeticaIngestEventSender.Encode(s) });
            }

            var customIds = new JArray();
            void Ids(params string[] pairs) {
                var ids = new Dictionary<string, string>();
                var input = new JArray();
                for (int i = 0; i < pairs.Length; i += 2) {
                    ids[pairs[i]] = pairs[i + 1];
                    input.Add(new JArray(pairs[i], pairs[i + 1]));
                }
                customIds.Add(new JObject { ["pairs"] = input, ["output"] = AssignmentEngine.EncodeCustomIds(ids, new List<string>()) });
            }
            Ids();
            Ids("device_unique_identifier", "abc");
            Ids("player", "p,1 x", "device_unique_identifier", "abc=");
            Ids("b", "2", "a", "1", "B", "3", "_", "4", "~", "5");
            Ids("login", "!*'()~-._", "\u00e9", "\ud83d\ude00");
            Ids("Z", "z", "a", "A", "\u00e9", "e");

            var backoff = new JArray();
            foreach (int failed in new[] { 0, 1, 2, 3, 7, 8, 9, 10, 30, 31, 1000 }) {
                foreach (double jitter in new[] { 0.5, 0.75, 1.0, 0.123456789 }) {
                    backoff.Add(new JObject {
                        ["failed_sends"] = failed, ["jitter"] = jitter,
                        ["delay_ms"] = MeticaIngestEventSender.BackoffMs(failed, jitter)
                    });
                }
            }
            var permanent = new JArray();
            foreach (long status in new long[] { 0, 199, 200, 202, 299, 302, 399, 400, 401, 403, 404, 407, 408, 409, 413, 429, 499, 500, 502, 503, 599 }) {
                permanent.Add(new JObject { ["status"] = status, ["permanent"] = MeticaIngestEventSender.IsPermanentFailure(status) });
            }

            return new JObject {
                ["description"] = "MeticaIngestEventSender.BuildBody (byte-exact request bodies; payload entries are " +
                                  "[key, type, value] as in event-validation.json; appVersion is left out when app_version is null), " +
                                  "Encode (query values), " +
                                  "AssignmentEngine.EncodeCustomIds (custom_user_ids), BackoffMs and IsPermanentFailure. " +
                                  "Request URLs: {base}/ingest/v1/events?appId=Encode(appId)&userId=Encode(userId)&platform=android; " +
                                  "see scenarios.json for full requests.",
                ["bodies"] = bodies,
                ["encode"] = encode,
                ["custom_user_ids"] = customIds,
                ["backoff"] = backoff,
                ["permanent_failure"] = permanent
            };
        }

        internal static JArray TypedEntries(Dictionary<string, object> payload) {
            var a = new JArray();
            foreach (KeyValuePair<string, object> p in payload) {
                switch (p.Value) {
                    case null: a.Add(new JArray(p.Key, "n")); break;
                    case string s: a.Add(new JArray(p.Key, "s", s)); break;
                    case bool b: a.Add(new JArray(p.Key, "b", b)); break;
                    case int i: a.Add(new JArray(p.Key, "i", i)); break;
                    case long l: a.Add(new JArray(p.Key, "l", l)); break;
                    case double d: a.Add(new JArray(p.Key, "d", d.ToString("R", System.Globalization.CultureInfo.InvariantCulture))); break;
                    default: throw new ArgumentException(p.Value.GetType().Name);
                }
            }
            return a;
        }
    }
}
