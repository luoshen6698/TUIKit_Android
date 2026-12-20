#!/usr/bin/env python3
"""Build a selected native Android brand, for example --brand baiyu --mode debug."""
import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

import build_xuyinfang_release as release


def export_release(commit, channel):
    source = release.OUTPUT
    proof = source / 'xuyinfang-release-source.json'
    info = json.loads(proof.read_bytes())
    expected = dict(brand='xuyinfang', package=release.PACKAGE, channel=channel,
                    commit=commit, originMain=commit, r8Checked=True,
                    brandConfigSha256=release.file_hash(release.ROOT / 'brands/xuyinfang/brand.json'))
    if any(info.get(k) != v for k, v in expected.items()):
        raise SystemExit('Release identity mismatch.')
    folder = source.parents[1] / 'brands' / info['brand'] / channel
    folder.mkdir(parents=True, exist_ok=True)
    name = f"xuyinfang-{info['versionName']}-build{info['versionCode']}-{channel}-release"
    with tempfile.TemporaryDirectory(dir=folder) as tmp:
        package = Path(tmp) / (name + '.apk')
        record = Path(tmp) / (name + '.json')
        shutil.copyfile(source / 'app-xuyinfang-release.apk', package)
        record.write_text(json.dumps(info, indent=2) + '\n')
        if release.file_hash(package) != info['sha256']:
            raise SystemExit('APK changed before export.')
        release.verify_source(commit)
        (folder / record.name).unlink(missing_ok=True)
        package.replace(folder / package.name)
        record.replace(folder / record.name)
        print(folder / package.name)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--brand', required=True, choices=['xuyinfang', 'baiyu'])
    parser.add_argument('--channel', default='universal',
                        choices=['universal', 'huawei', 'honor', 'xiaomi', 'oppo', 'vivo'])
    parser.add_argument('--mode', choices=['debug', 'release'], required=True)
    parser.add_argument('--commit')
    args = parser.parse_args()
    env = dict(os.environ, XINGDUN_RELEASE_CHANNEL=args.channel)
    if args.mode == 'debug':
        flavor = args.brand.capitalize()
        env.update(JAVA_HOME=str(release.JDK), ANDROID_HOME=str(release.SDK))
        subprocess.run(['./gradlew', '--max-workers=2', '-Pbrand=' + args.brand,
                        '-PXINGDUN_RELEASE_CHANNEL=' + args.channel,
                        f':app:test{flavor}DebugUnitTest', f':app:assemble{flavor}Debug'],
                       cwd=release.ROOT / 'chat/demo', env=env, check=True)
        return
    if args.brand == 'baiyu':
        parser.error('Baiyu release requires approved public legal documents, invitation links and independent signing.')
    if not args.commit:
        parser.error('Release requires --commit.')
    subprocess.run([sys.executable, str(Path(release.__file__)), '--commit', args.commit],
                   cwd=release.ROOT, env=env, check=True)
    export_release(args.commit, args.channel)


if __name__ == '__main__':
    main()
