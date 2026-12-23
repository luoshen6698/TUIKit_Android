"""Read-only release checks against the packaged APK and merged R8 rules."""
import json
import re
import subprocess
import zipfile
from pathlib import Path

APP = "io.trtc.tuikit.chat.demo.xingdun.push.XingDun"
ENTRY = "com.tencent.qcloud.tim.push.TIMPushEntry"
BRIDGE = "com.tencent.timpush."
# Initialization provider suffix, SDK bridge suffix, required manifest components.
VENDORS = {
    "huawei": ("Huawei", "HuaWei", {
        "service": [APP + "HuaweiPushMessageService"],
        "provider": [APP + "AGConnectInitializer", APP + "HuaweiAAIDInitializer"],
        "meta-data": ["com.huawei.hms.client.appid"]}),
    "honor": ("Honor", "Honor", {"service": [APP + "HonorPushMessageService"]}),
    "xiaomi": ("Xiaomi", "XiaoMi", {"receiver": [APP + "XiaomiPushMessageReceiver"]}),
    "oppo": ("OPPO", "OPPO", {"service": [BRIDGE + "oppo.TIMPushMessageServiceBelowQ",
                                         BRIDGE + "oppo.TIMPushMessageServiceQAndAbove"]}),
    "vivo": ("Vivo", "VIVO", {"receiver": [BRIDGE + "vivo.TIMPushVIVOMessageReceiverImpl"],
                             "service": ["com.vivo.push.sdk.service.CommandClientService"],
                             "meta-data": ["com.vivo.push.api_key", "com.vivo.push.app_id"]}),
}


def _rules(text):
    if not any(line.partition("#")[0].strip() for line in text.splitlines()):
        raise SystemExit("Missing merged release R8 configuration.")
    for line in text.splitlines():
        parts = line.partition("#")[0].split(maxsplit=1)
        if not parts:
            continue
        if parts[0] in ("-ignorewarnings", "-dontshrink", "-dontobfuscate", "-dontoptimize"):
            raise SystemExit("Global R8 suppression or disabled release optimization.")
        if parts[0] == "-dontwarn" and (len(parts) == 1 or any(
                not arg.strip(" \t.*?%") for arg in parts[1].split(","))):
            raise SystemExit("Global R8 -dontwarn is forbidden.")


def _manifest(tree):
    result = set()
    for element in re.split(r"\n\s*E: ", tree):
        name = re.search(r'A: android:name[^=\n]*="([^"]+)"', element)
        if name and not re.search(r"A: android:enabled[^\n]*=\(type 0x12\)0x0\b", element):
            result.add((element.split()[0], name.group(1)))
    if not any(tag == "activity" for tag, _ in result):
        raise SystemExit("Unable to read APK manifest components.")
    return result


def _definitions(tool, apk):
    # Read actual class definitions across all dex files, never string references.
    classes = set()
    with subprocess.Popen([str(tool), "-n", str(apk)], stdout=subprocess.PIPE,
                          stderr=subprocess.DEVNULL) as proc:
        for line in proc.stdout:
            if b"Class descriptor" in line:
                match = re.match(rb"\s*Class descriptor\s*:\s*'L([^']+);'", line)
                if match:
                    classes.add(match[1].decode("utf8", "replace").replace("/", "."))
    if proc.returncode or not classes:
        raise SystemExit("Unable to verify APK DEX definitions.")
    return classes


def _verify(channel, enabled, components, classes, cfg):
    expected = ({"huawei", channel} if channel in VENDORS else set(VENDORS)) if enabled else set()
    names = {name for _, name in components}
    packaged = names | classes
    required = {("provider", APP + "TIMPushInitializer")} if enabled else set()
    if (ENTRY in classes) != enabled or ENTRY in names or (
            not enabled and APP + "TIMPushInitializer" in packaged):
        raise SystemExit("Packaged TIMPush differs from the requested push mode.")
    for vendor, (label, sdk, extras) in VENDORS.items():
        prefix = BRIDGE + vendor + "."
        bridge = prefix + "TIMPush" + sdk + "Service"
        provider = APP + label + "PushInitializer"
        if vendor not in expected:
            if provider in packaged or any(s.startswith(prefix) for s in packaged):
                raise SystemExit("Unexpected push vendor: " + vendor)
            continue
        if bridge not in classes or bridge in names:
            raise SystemExit("Missing or incorrectly registered push bridge: " + vendor)
        if not re.fullmatch(r"[1-9]\d*", str(cfg.get(vendor + "PushBussinessId"))):
            raise SystemExit("Missing packaged push configuration: " + vendor)
        required.add(("provider", provider))
        required.update((tag, name) for tag, values in extras.items() for name in values)
    for tag, name in sorted(required):
        if (tag, name) not in components or (tag != "meta-data" and name not in classes):
            raise SystemExit("Missing push component or DEX definition: " + name)


def verify_push(apk: Path, config: Path, channel: str, enabled: bool, build_tools: Path, package: str) -> None:
    try:
        _rules(config.read_text(encoding="utf8"))
        cfg = {}
        asset = "assets/timpush-configs.json"
        with zipfile.ZipFile(apk) as archive:
            if archive.namelist().count(asset) != int(enabled):
                raise SystemExit("Packaged push assets differ from the requested push mode.")
            if enabled:
                cfg = json.loads(archive.read(asset))[package]
                if not isinstance(cfg, dict):
                    raise SystemExit("Invalid packaged push configuration.")
        tree = subprocess.check_output([str(build_tools / "aapt"), "dump", "xmltree",
                                        str(apk), "AndroidManifest.xml"],
                                       stderr=subprocess.DEVNULL, text=True, errors="replace")
        _verify(channel, enabled, _manifest(tree), _definitions(build_tools / "dexdump", apk), cfg)
    except (OSError, ValueError, TypeError, KeyError, zipfile.BadZipFile, subprocess.SubprocessError):
        raise SystemExit("Unable to read release APK, push configuration or R8 rules.") from None
