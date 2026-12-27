#!/usr/bin/env python3
"""Makes update.json for the APKs of a release build, so installed copies of Aurora can update themselves.

    python3 scripts/publish.py OUT_DIR "What is new" "Another thing that is new"

OUT_DIR gets the APKs and update.json. They belong on the "android" branch of the repository that
updateFeed in app/build.gradle.kts points at. GitHub keeps serving an old file for up to five minutes, so
push the APKs first and update.json a little later.
"""
import hashlib, json, pathlib, shutil, sys

NAMES = {"arm64-v8a": "Aurora-Phone.apk", "armeabi-v7a": "Aurora-GoogleTV.apk"}

out = pathlib.Path(sys.argv[1])
build = pathlib.Path(__file__).parent.parent / "app/build/outputs/apk/release"
built = json.loads((build / "output-metadata.json").read_text())["elements"]
out.mkdir(parents=True, exist_ok=True)
files = {}
for e in built:
    abi = next(f["value"] for f in e["filters"] if f["filterType"] == "ABI")
    name = NAMES.get(abi, f"Aurora-{abi}.apk")
    shutil.copy(build / e["outputFile"], out / name)
    data = (out / name).read_bytes()
    files[abi] = {"name": name, "size": len(data), "sha256": hashlib.sha256(data).hexdigest()}
update = {"code": built[0]["versionCode"], "version": built[0]["versionName"], "notes": sys.argv[2:], "files": files}
(out / "update.json").write_text(json.dumps(update, indent=2, ensure_ascii=False) + "\n")
print(json.dumps(update, indent=2, ensure_ascii=False))
