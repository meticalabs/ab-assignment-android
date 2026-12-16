#!/usr/bin/env bash
# Regenerates spec/golden-vectors from the Unity package runtime of an ab-assignment-unity checkout, compiled
# unchanged and run on the Mono that ships with the Unity editor. See GENERATING.md.
set -euo pipefail

if [ "$#" -ne 1 ]; then
    echo "usage: $0 <path-to-ab-assignment-unity-checkout>" >&2
    exit 64
fi

spec_dir="$(cd "$(dirname "$0")" && pwd)"
checkout="$(cd "$1" && pwd)"
package_path_in_repo="Packages/com.abassignment.unity"
unity="${UNITY_EDITOR:-/Applications/Unity/Hub/Editor/6000.6.3f1/Unity.app/Contents/MacOS/Unity}"
work="$spec_dir/.generator-work"

if [ ! -x "$unity" ]; then
    echo "error: Unity editor not found at $unity (set UNITY_EDITOR)" >&2
    exit 1
fi
# macOS: Unity.app/Contents/MonoBleedingEdge; Linux: Editor/Data/MonoBleedingEdge.
mono_root=""
for candidate in "$(dirname "$unity")/../MonoBleedingEdge" "$(dirname "$unity")/Data/MonoBleedingEdge"; do
    if [ -x "$candidate/bin/mono" ]; then
        mono_root="$(cd "$candidate" && pwd)"
        break
    fi
done
if [ -z "$mono_root" ]; then
    echo "error: no MonoBleedingEdge next to $unity" >&2
    exit 1
fi
if [ ! -f "$checkout/$package_path_in_repo/package.json" ]; then
    echo "error: $checkout/$package_path_in_repo/package.json not found; pass the root of an ab-assignment-unity checkout" >&2
    exit 1
fi
runtime_changes="$(git -C "$checkout" status --porcelain -- "$package_path_in_repo/Runtime")"
if [ -n "$runtime_changes" ]; then
    echo "error: uncommitted changes under $package_path_in_repo/Runtime; the vectors must come from a commit:" >&2
    echo "$runtime_changes" >&2
    exit 1
fi
package_commit="$(git -C "$checkout" rev-parse --short=7 HEAD)"
editor_version="$("$unity" -version 2>/dev/null | head -n 1)"

rm -rf "$work"
mkdir -p "$work/runtime" "$work/project/Assets" "$work/project/Packages" "$work/project/ProjectSettings" "$work/bin"
git -C "$checkout" archive --format=tar "$package_commit" "$package_path_in_repo/Runtime" | tar -x -C "$work/runtime"

# Json.NET as the Unity package gets it: the com.unity.nuget.newtonsoft-json package (3.2.1 is Json.NET 13.0.2),
# resolved by the editor in an empty project.
echo "m_EditorVersion: $editor_version" > "$work/project/ProjectSettings/ProjectVersion.txt"
cat > "$work/project/Packages/manifest.json" <<EOF
{
  "dependencies": {
    "com.unity.nuget.newtonsoft-json": "3.2.1"
  }
}
EOF
"$unity" -batchmode -nographics -quit -projectPath "$work/project" -logFile "$work/unity.log"
newtonsoft="$(find "$work/project/Library/PackageCache" -path "*com.unity.nuget.newtonsoft-json@*/Runtime/Newtonsoft.Json.dll" | head -n 1)"
if [ -z "$newtonsoft" ]; then
    echo "error: Unity did not resolve com.unity.nuget.newtonsoft-json; see $work/unity.log" >&2
    exit 1
fi
cp "$newtonsoft" "$work/bin/Newtonsoft.Json.dll"

"$mono_root/bin/mono" "$mono_root/lib/mono/4.5/csc.exe" -nologo -langversion:latest -define:DEVELOPMENT_BUILD \
    -nowarn:CS0618,CS0067,CS0649,CS0414 -out:"$work/bin/VectorGen.exe" -r:"$work/bin/Newtonsoft.Json.dll" \
    -r:System.Net.Http.dll -r:System.Numerics.dll -r:"$mono_root/lib/mono/4.5/Facades/netstandard.dll" \
    "$work/runtime/$package_path_in_repo/Runtime/"*.cs "$spec_dir/generator/"*.cs

"$mono_root/bin/mono" "$work/bin/VectorGen.exe" "$spec_dir/golden-vectors" "$package_commit" \
    "$spec_dir/generator/inputs-ramp.json" "$editor_version"
rm -rf "$work"
echo "wrote $spec_dir/golden-vectors from ab-assignment-unity $package_commit"
