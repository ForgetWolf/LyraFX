"""Compare actual APK files and compressed ZIP entries; no Gradle/Android dependencies."""
import json
import os
from pathlib import Path
from zipfile import ZipFile


def inspect(variant):
    apks = list(Path(f"app/build/outputs/apk/{variant}").glob("*.apk"))
    if len(apks) != 1:
        raise RuntimeError(f"Expected one {variant} APK, found {len(apks)}")
    apk = apks[0]
    parts = dict.fromkeys(["DEX", "Resources", "Assets", "Native", "Other"], 0)
    with ZipFile(apk) as archive:
        for entry in archive.infolist():
            name = entry.filename
            if name.endswith(".dex"):
                group = "DEX"
            elif name == "resources.arsc" or name.startswith("res/"):
                group = "Resources"
            elif name.startswith("assets/"):
                group = "Assets"
            elif name.startswith("lib/"):
                group = "Native"
            else:
                group = "Other"
            parts[group] += entry.compress_size
    return {"apk": apk.name, "bytes": apk.stat().st_size, "compressed_entries": parts}


def main():
    debug, compact = inspect("debug"), inspect("compact")
    reduction = 100 * (1 - compact["bytes"] / debug["bytes"])
    report = {"debug": debug, "compact": compact, "reduction_percent": reduction}
    target = Path("app/build/reports/apk-size.json")
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    lines = ["### APK size comparison", "", "| Item | Debug | Compact |", "|---|---:|---:|"]
    lines.append(f"| APK total | {debug['bytes']:,} B | {compact['bytes']:,} B |")
    for group in debug["compressed_entries"]:
        lines.append(f"| {group} (ZIP compressed) | {debug['compressed_entries'][group]:,} B | {compact['compressed_entries'][group]:,} B |")
    lines.extend(["", f"APK size reduction: {reduction:.1f}%.", "", "ZIP groups exclude ZIP/signing overhead; APK total is the installable file size."])
    summary = "\n".join(lines) + "\n"
    print(summary)
    if path := os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(path, "a", encoding="utf-8") as output:
            output.write(summary)


if __name__ == "__main__":
    main()
