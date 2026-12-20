"""Exercise release checks with real local Git repositories, without external access."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import build_xuyinfang_release as release


class R8Tests(unittest.TestCase):
    def build(self, log):
        return release.run_gradle([sys.executable, '-c', 'import sys; print(sys.argv[1], file=sys.stderr)', log],
                                  Path.cwd(), os.environ)

    def test_fresh_and_cached(self):
        task = '> Task :app:minifyXuyinfangReleaseWithR8'
        self.assertEqual(self.build(task + '\nBUILD SUCCESSFUL'), 0)
        for status in ('UP-TO-DATE', 'SKIPPED', 'FROM-CACHE', 'NO-SOURCE', ''):
            with self.subTest(status=status), self.assertRaisesRegex(SystemExit, 'No fresh'):
                self.build(task + ' ' + status if status else 'BUILD SUCCESSFUL')

    def test_warnings_with_success_exit(self):
        for warning in ('WARNING: vivo.jar: R8: Expected stack map table for method',
                        'WARNING: R8: Missing class org.bouncycastle.crypto.BlockCipher',
                        'WARNING: R8: new diagnostic'):
            with self.subTest(warning=warning), self.assertRaisesRegex(SystemExit, 'diagnostics'):
                self.build('> Task :app:minifyXuyinfangReleaseWithR8\n' + warning)


class ReleaseSourceTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        base = Path(temp.name).resolve()
        self.repo, self.remote, self.output = base / 'checkout', base / 'origin.git', base / 'apk/xuyinfang/release'
        self.repo.mkdir()
        self.output.mkdir(parents=True)
        self.marker = self.output / 'xuyinfang-release-source.json'
        self.apk = self.output / 'app-xuyinfang-release.apk'
        self.start(patch.dict(os.environ, GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL=os.devnull,
                              GIT_ALLOW_PROTOCOL='file', XINGDUN_RELEASE_CHANNEL='vivo'))
        self.start(patch.multiple(release, ROOT=self.repo, SOURCE=self.repo,
                                  ORIGIN=str(self.remote), OUTPUT=self.output))
        self.git('init', '-b', 'main')
        self.git('config', 'user.name', 'Release source test')
        self.git('config', 'user.email', 'test@example.invalid')
        self.source = self.repo / 'source.txt'
        self.source.write_text('old\n')
        self.git('add', 'source.txt')
        self.git('commit', '-m', 'first')
        self.old = self.git('rev-parse', 'HEAD')
        self.source.write_text('new\n')
        self.git('commit', '-am', 'second')
        self.current = self.git('rev-parse', 'HEAD')
        self.git('clone', '--bare', '--quiet', '.', str(self.remote))
        self.git('remote', 'add', 'origin', str(self.remote))
        self.git('update-ref', 'refs/remotes/origin/main', self.current)

    def start(self, mock):
        self.addCleanup(mock.stop)
        return mock.start()

    def git(self, *args):
        return subprocess.check_output(['git', *args], cwd=self.repo, text=True).strip()

    def invoke(self, sha, *flags):
        with patch.object(sys, 'argv', ['build_xuyinfang_release.py', '--commit', sha, *flags]):
            return release.main()

    def test_live_match_despite_stale_cached_ref_and_local_materials(self):
        self.git('update-ref', 'refs/remotes/origin/main', self.old)
        for name in ('logo.png', 'signing/sample.cer', '安卓截图/a.png', '备案+软著资料 (叙音坊).md'):
            path = self.repo / name
            path.parent.mkdir(exist_ok=True)
            path.write_text('material')
        self.assertEqual(self.invoke(self.current, '--source-only'), 0)
        self.assertEqual(self.git('rev-parse', 'origin/main'), self.old)

    def test_local_behind_with_falsely_matching_cache(self):
        self.git('switch', '-q', '-C', 'main', self.old)
        self.git('update-ref', 'refs/remotes/origin/main', self.old)
        with self.assertRaisesRegex(SystemExit, self.current):
            self.invoke(self.old, '--source-only')
        self.assertEqual(self.git('rev-parse', 'HEAD'), self.old)

    def test_unpublished_local_commit_cannot_start_build(self):
        self.git('-C', str(self.remote), 'update-ref', 'refs/heads/main', self.old)
        with patch.object(release, 'run_gradle') as gradle, self.assertRaisesRegex(SystemExit, self.old):
            self.invoke(self.current, ':app:assembleRelease')
        gradle.assert_not_called()

    def test_missing_remote_main(self):
        self.git('-C', str(self.remote), 'update-ref', '-d', 'refs/heads/main')
        with self.assertRaisesRegex(SystemExit, 'Cannot verify live'):
            self.invoke(self.current, '--source-only')

    def test_unreachable_remote(self):
        self.remote.rename(self.remote.with_suffix('.offline'))
        with self.assertRaisesRegex(SystemExit, 'Cannot verify live'):
            self.invoke(self.current, '--source-only')

    def test_timeout_and_invalid_ref_output(self):
        with patch.object(subprocess, 'run', side_effect=subprocess.TimeoutExpired('git', 30)), \
                self.assertRaisesRegex(SystemExit, 'Cannot verify live'):
            release.live_main()
        row = self.current.encode() + b'\trefs/heads/main\n'
        for raw in (b'', row + row, row.replace(b'heads', b'tags'), row[1:], b'not-a-sha\trefs/heads/main\n'):
            with patch.object(subprocess, 'run', return_value=subprocess.CompletedProcess([], 0, raw)), \
                    self.assertRaisesRegex(SystemExit, 'exactly one'):
                release.live_main()

    def test_unapproved_head_and_origin(self):
        with self.assertRaisesRegex(SystemExit, 'at the approved commit'):
            self.invoke(self.old, '--source-only')
        with self.assertRaisesRegex(SystemExit, '40-character'):
            self.invoke(self.current[:8], '--source-only')
        self.git('remote', 'set-url', 'origin', str(self.repo))
        with self.assertRaisesRegex(SystemExit, 'not the approved repository'):
            self.invoke(self.current, '--source-only')

    def test_dirty_sources_and_hidden_flags(self):
        self.source.write_text('local edit')
        with self.assertRaisesRegex(SystemExit, 'contains changes'):
            self.invoke(self.current, '--source-only')
        self.git('update-index', '--assume-unchanged', 'source.txt')
        with self.assertRaisesRegex(SystemExit, 'hidden Git'):
            self.invoke(self.current, '--source-only')

    def test_dry_run_leaves_previous_evidence_untouched(self):
        self.marker.write_text('previous')
        for option in ('-m', '--dry-run'):
            with self.assertRaisesRegex(SystemExit, 'dry runs'):
                self.invoke(self.current, ':app:assembleRelease', option)
        self.assertEqual(self.marker.read_text(), 'previous')

    def mock_build(self, action):
        jdk = self.output / 'jdk'
        (jdk / 'bin').mkdir(parents=True)
        (jdk / 'bin/java').touch()
        self.start(patch.multiple(release, JDK=jdk, KEYSTORE=self.source))
        run = subprocess.run

        def simulate(cmd, *args, **kwargs):
            if cmd[0] == 'security':
                return subprocess.CompletedProcess(cmd, 0, 'fixture')
            return run(cmd, *args, **kwargs)

        self.start(patch.object(subprocess, 'run', side_effect=simulate))
        self.gradle = self.start(patch.object(release, 'run_gradle', side_effect=action))

    def test_remote_changes_during_build(self):
        self.git('switch', '-q', '-C', 'main', self.old)
        self.git('-C', str(self.remote), 'update-ref', 'refs/heads/main', self.old)
        self.marker.write_text('previous')

        def advance(*args, **kwargs):
            self.git('-C', str(self.remote), 'update-ref', 'refs/heads/main', self.current)
            self.apk.write_bytes(b'build')
            return 0

        self.mock_build(advance)
        with patch.object(release, 'record_artifact') as record, self.assertRaisesRegex(SystemExit, self.current):
            self.invoke(self.old, ':app:assembleRelease')
        record.assert_not_called()
        self.assertFalse(self.marker.exists())

    def test_matching_build_checks_twice_then_records(self):
        self.mock_build(lambda *args, **kwargs: 0)
        with patch.object(release, 'live_main', wraps=release.live_main) as live, \
                patch.object(release, 'record_artifact') as record:
            self.assertEqual(self.invoke(self.current, ':app:assembleRelease'), 0)
        self.assertEqual(live.call_count, 2)
        self.assertIn(":app:assembleXuyinfangRelease", self.gradle.call_args.args[0])
        self.assertIn("-Pbrand=xuyinfang", self.gradle.call_args.args[0])
        self.assertEqual(self.gradle.call_args.args[0][-3:], [':app:minifyXuyinfangReleaseWithR8', '--rerun', '--no-build-cache'])
        record.assert_called_once_with(self.current, 'vivo', self.current, None, None, True)

    def test_failed_r8_check_cannot_leave_valid_marker(self):
        self.mock_build(SystemExit('R8 failed'))
        self.marker.write_text('previous')
        with self.assertRaisesRegex(SystemExit, 'R8 failed'):
            self.invoke(self.current, ':app:packageRelease')
        self.assertFalse(self.marker.exists())

    def test_legacy_script_rejects_mixed_brand(self):
        for extra in ('-Pbrand=baiyu', ':app:assembleBaiyuRelease'):
            with self.assertRaisesRegex(SystemExit, 'Only Xuyinfang'):
                self.invoke(self.current, ':app:assembleRelease', extra)

    def test_old_apk_cannot_be_relabelled(self):
        config = self.repo / 'brands/xuyinfang/brand.json'
        config.parent.mkdir(parents=True)
        config.write_text('{}')
        self.apk.write_bytes(b'old')
        metadata = dict(variantName='xuyinfangRelease', applicationId=release.PACKAGE, elements=[dict(outputFile=self.apk.name,
                                                                     versionName='1.0.0', versionCode=1)])
        (self.output / 'output-metadata.json').write_text(json.dumps(metadata))
        tool_dir = self.output / 'build-tools/1'
        tool_dir.mkdir(parents=True)
        for name in ('aapt', 'apksigner'):
            (tool_dir / name).touch()
        identity = "package: name='com.xuyinfang.app' versionCode='1' versionName='1.0.0'"
        manifest = 'A: name="com.xuyinfang.distribution.channel"\nA: value="vivo"'
        signer = 'certificate SHA-256 digest: a91fe88accabec6d404da6f93e8f1494f52b12c617c142d91d6cee6f25dc82ff'
        for responses, message in [([identity.replace('xuyinfang', 'baiyu365')], 'identity'),
                                   ([identity, manifest, 'incorrect'], 'certificate')]:
            with patch.object(release, 'SDK', self.output), patch.object(subprocess, 'check_output', side_effect=responses), self.assertRaisesRegex(SystemExit, message):
                release.record_artifact(self.current, 'vivo', self.current, None, None, True)
        with patch.object(release, 'SDK', self.output), patch.object(release, 'verify_push') as verify, \
                patch.object(subprocess, 'check_output', side_effect=[identity, manifest, signer] * 3):
            with self.assertRaisesRegex(SystemExit, 'Unchanged APK'):
                release.record_artifact(self.current, 'vivo', self.current, release.apk_stamp(), b'old proof', True)
            self.assertFalse(self.marker.exists())
            release.record_artifact(self.current, 'vivo', self.current, None, None, True)
            verify.assert_called_with(self.apk, self.output.parents[2] / 'mapping/xuyinfangRelease/configuration.txt',
                                      'vivo', True, tool_dir)
            self.assertEqual((self.output.parents[1] / 'release/app-release.apk').read_bytes(), b'old')
            proof = self.marker.read_bytes()
            self.assertEqual(json.loads(proof)['originMain'], self.current)
            self.assertTrue(json.loads(proof)['r8Checked'])
            release.record_artifact(self.current, 'vivo', self.current, release.apk_stamp(), proof, True)
            self.assertEqual(self.marker.read_bytes(), proof)


if __name__ == '__main__':
    unittest.main()
