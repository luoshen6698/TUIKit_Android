"""Exercise the release gate without real credentials, network or a connected device."""
import io
from pathlib import Path
import unittest
from unittest.mock import MagicMock, patch

import release_push_checks as gate


class PushChecks(unittest.TestCase):
    def setUp(self):
        self.parts = {("provider", gate.APP + "TIMPushInitializer"),
                      ("provider", gate.APP + "HuaweiPushInitializer"),
                      ("provider", gate.APP + "AGConnectInitializer"),
                      ("provider", gate.APP + "HuaweiAAIDInitializer"),
                      ("service", gate.APP + "HuaweiPushMessageService"),
                      ("meta-data", "com.huawei.hms.client.appid")}
        self.dex = {name for tag, name in self.parts if tag != "meta-data"}
        self.bridge = "com.tencent.timpush.huawei.TIMPushHuaWeiService"
        self.dex.update((gate.ENTRY, self.bridge))
        self.cfg = {"huaweiPushBussinessId": 1}

    def test_huawei_and_disabled(self):
        gate._verify("huawei", True, self.parts, self.dex, self.cfg)
        gate._verify("huawei", False, set(), set(), {})
        with self.assertRaises(SystemExit):
            gate._verify("huawei", False, self.parts, self.dex, {})

    def test_reject_broken_release(self):
        for channel, parts, classes, config in [
                ("honor", self.parts, self.dex, self.cfg),
                ("huawei", self.parts, self.dex - {self.bridge}, self.cfg),
                ("huawei", self.parts, self.dex, {}),
                ("huawei", self.parts, self.dex | {"com.tencent.timpush.vivo.Other"}, self.cfg),
                ("huawei", self.parts | {("provider", self.bridge)}, self.dex, self.cfg)]:
            with self.subTest(channel=channel), self.assertRaises(SystemExit):
                gate._verify(channel, True, parts, classes, config)
        for component in self.parts:
            with self.subTest(component=component), self.assertRaises(SystemExit):
                gate._verify("huawei", True, self.parts - {component}, self.dex, self.cfg)

    def test_vendor_matrix(self):
        for vendor, (label, sdk, extras) in gate.VENDORS.items():
            self.parts.add(("provider", gate.APP + label + "PushInitializer"))
            self.parts.update((tag, v) for tag, values in extras.items() for v in values)
            self.dex.add(gate.BRIDGE + vendor + ".TIMPush" + sdk + "Service")
            self.cfg[vendor + "PushBussinessId"] = 1
        self.dex.update(name for tag, name in self.parts if tag != "meta-data")
        gate._verify("universal", True, self.parts, self.dex, self.cfg)
        for dedicated in gate.VENDORS:
            with self.subTest(dedicated=dedicated), self.assertRaises(SystemExit):
                gate._verify(dedicated, True, self.parts, self.dex, self.cfg)

    def test_manifest_and_dex_are_not_string_searches(self):
        tree = '''E: manifest (line=1)
  E: activity (line=2)
    A: android:name(0x01010003)="Main"
  E: service (line=3)
    A: android:name(0x01010003)="Disabled"
    A: android:enabled(0x0101000e)=(type 0x12)0x0
  E: action (line=4)
    A: android:name(0x01010003)="NotService"'''
        manifest = gate._manifest(tree)
        self.assertIn(("activity", "Main"), manifest)
        self.assertNotIn(("service", "Disabled"), manifest)
        self.assertNotIn(("service", "NotService"), manifest)
        proc = MagicMock(returncode=0)
        proc.stdout = io.BytesIO(b"  Class descriptor  : 'La/b;'\n  Superclass : 'Lc/d;'\n")
        with patch.object(gate.subprocess, "Popen") as popen:
            popen.return_value.__enter__.return_value = proc
            self.assertEqual(gate._definitions("dexdump", "sample.apk"), {"a.b"})

    def test_packaged_assets(self):
        with patch.object(Path, "read_text", return_value="-keep class x"), \
                patch.object(gate.zipfile, "ZipFile") as archive:
            apk = archive.return_value.__enter__.return_value
            for enabled, assets in ((True, []), (False, ["assets/timpush-configs.json"])):
                apk.namelist.return_value = assets
                with self.subTest(enabled=enabled), self.assertRaisesRegex(SystemExit, "assets"):
                    gate.verify_push(Path("apk"), Path("rules"), "vivo", enabled, Path("tools"), "com.xuyinfang.app")
            apk.read.return_value = b"invalid sensitive payload"
            with self.assertRaises(SystemExit) as error:
                gate.verify_push(Path("apk"), Path("rules"), "vivo", True, Path("tools"), "com.xuyinfang.app")
            self.assertNotIn("sensitive", str(error.exception))
            apk.read.return_value = b'{"com.xuyinfang.app":{}}'
            with self.assertRaisesRegex(SystemExit, "Unable to read"):
                gate.verify_push(Path("apk"), Path("rules"), "vivo", True, Path("tools"), "com.sparuscorp.xuyinfangim")

    def test_r8(self):
        gate._rules("# -ignorewarnings\n-dontwarn com.vendor.optional.**")
        for rule in ("", "-ignorewarnings # hidden", "-dontwarn", "-dontwarn **",
                     "-dontwarn x.**, ***", "-dontshrink", "-dontoptimize", "-dontobfuscate"):
            with self.subTest(rule=rule), self.assertRaises(SystemExit):
                gate._rules(rule)


if __name__ == "__main__":
    unittest.main()
