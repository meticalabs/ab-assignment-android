// Minimal stand-ins for the UnityEngine types the package runtime references, so it compiles on plain .NET.
// None of them run in the vector generator: the engine is created through ResetForTests with fakes.
using System;
using System.Collections.Generic;

namespace UnityEngine {
    public enum LogType { Error, Assert, Warning, Log, Exception }

    public static class Debug {
        public static void Log(object message) { }
        public static void LogWarning(object message) { }
        public static void LogError(object message) { }
    }

    public static class PlayerPrefs {
        private static readonly Dictionary<string, string> Values = new Dictionary<string, string>();
        public static bool HasKey(string key) => Values.ContainsKey(key);
        public static string GetString(string key) {
            if (Values.TryGetValue(key, out string v)) {
                return v;
            }
            return "";
        }
        public static void SetString(string key, string value) => Values[key] = value;
        public static void DeleteKey(string key) => Values.Remove(key);
        public static void Save() { }
    }

    public class Object {
        public static void DontDestroyOnLoad(Object target) { }
    }

    public class Component : Object { }
    public class Behaviour : Component { }
    public class MonoBehaviour : Behaviour { }

    public enum HideFlags { None = 0, HideInHierarchy = 1 }

    public class GameObject : Object {
        public GameObject(string name) { }
        public HideFlags hideFlags;
        public T AddComponent<T>() where T : Component => null;
    }

    public static class Application {
        public static bool isPlaying => false;
        public static string version => "0.0.0-stub";
    }

    public enum RuntimeInitializeLoadType { AfterSceneLoad, BeforeSceneLoad, AfterAssembliesLoaded, BeforeSplashScreen, SubsystemRegistration }

    [AttributeUsage(AttributeTargets.Method)]
    public sealed class RuntimeInitializeOnLoadMethodAttribute : Attribute {
        public RuntimeInitializeOnLoadMethodAttribute(RuntimeInitializeLoadType loadType) { }
    }

    public class AsyncOperation {
        public event Action<AsyncOperation> completed;
    }
}

namespace UnityEngine.Networking {
    public class UploadHandler { }
    public sealed class UploadHandlerRaw : UploadHandler { public UploadHandlerRaw(byte[] data) { } }
    public class DownloadHandler { }
    public sealed class DownloadHandlerBuffer : DownloadHandler { }
    public sealed class UnityWebRequestAsyncOperation : AsyncOperation { }

    public sealed class UnityWebRequest : IDisposable {
        public const string kHttpVerbPOST = "POST";
        public enum Result { InProgress, Success, ConnectionError, ProtocolError, DataProcessingError }
        public UnityWebRequest(string url, string method) { }
        public UploadHandler uploadHandler;
        public DownloadHandler downloadHandler;
        public int timeout;
        public Result result;
        public long responseCode;
        public string error;
        public void SetRequestHeader(string name, string value) { }
        public UnityWebRequestAsyncOperation SendWebRequest() => throw new NotSupportedException("stub");
        public void Dispose() { }
    }
}
