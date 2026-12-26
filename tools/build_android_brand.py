#!/usr/bin/env python3
"""Build a selected native Android brand, for example --brand baiyu --mode debug."""
import argparse
import json
import os
import shutil
import subprocess
import tempfile
from pathlib import Path

import build_xuyinfang_release as release


def export_release(commit, channel, brand):
    release.check_channel(brand, channel)
    source = release.release_dir(brand)
    proof = source / f'{brand}-release-source.json'
    info = json.loads(proof.read_bytes())
    config = release.ROOT / 'brands' / brand / 'brand.json'
    settings = json.loads(config.read_bytes())
    expected = dict(brand=brand, package=settings['applicationId'], channel=channel,
                    commit=commit, originMain=commit, r8Checked=True,
                    brandConfigSha256=release.file_hash(config))
    if brand == 'baiyu':
        expected.update(offlinePush=False, certificateSha256=settings['android']['releaseCertificateSha256'])
    elif brand == 'xuyinfangim':
        expected.update(certificateSha256=release.CERTIFICATE,
                        baseBrandConfigSha256=release.file_hash(config.parents[1] / 'xuyinfang/brand.json'))
    if any(info.get(k) != v for k, v in expected.items()):
        raise SystemExit('Release identity mismatch.')
    folder = source.parents[1] / 'brands' / info['brand'] / channel
    folder.mkdir(parents=True, exist_ok=True)
    name = f"{brand}-{info['versionName']}-build{info['versionCode']}-{channel}-release"
    with tempfile.TemporaryDirectory(dir=folder) as tmp:
        package = Path(tmp) / (name + '.apk')
        record = Path(tmp) / (name + '.json')
        shutil.copyfile(source / f'app-{brand}-release.apk', package)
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
    parser.add_argument('--brand', required=True, choices=['xuyinfang', 'baiyu', 'xuyinfangim'])
    parser.add_argument('--channel', default='universal',
                        choices=['universal', *release.STORES])
    parser.add_argument('--mode', choices=['debug', 'release'], required=True)
    parser.add_argument('--commit')
    args = parser.parse_args()
    release.check_channel(args.brand, args.channel)
    env = dict(os.environ, XINGDUN_RELEASE_CHANNEL=args.channel)
    if args.mode == 'debug':
        release.verify_checkout()
        flavor = args.brand.capitalize()
        env.update(JAVA_HOME=str(release.JDK), ANDROID_HOME=str(release.SDK))
        subprocess.run(['./gradlew', '--max-workers=2', '-Pbrand=' + args.brand,
                        '-PXINGDUN_RELEASE_CHANNEL=' + args.channel,
                        f':app:test{flavor}DebugUnitTest', f':app:assemble{flavor}Debug'],
                       cwd=release.ROOT / 'chat/demo', env=env, check=True)
        return
    if not args.commit:
        parser.error('Release requires --commit.')
    status = release.build_signed(args.commit, args.brand, args.channel)
    if status:
        raise SystemExit(status)
    export_release(args.commit, args.channel, args.brand)


if __name__ == '__main__':
    main()
