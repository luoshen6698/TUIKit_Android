#!/usr/bin/env python3
"""Build a signed Xuyinfang APK from the approved, published main commit."""
import argparse
import shutil
import tempfile
import hashlib
import json
import os
import re
from pathlib import Path
import subprocess
import sys

from release_push_checks import verify_push

ROOT = Path(__file__).resolve().parents[1]
SOURCE = Path.home() / 'Documents/project/TEIM/TUIKit_Android'
ORIGIN = 'https://github.com/luoshen6698/TUIKit_Android.git'
OUTPUT = ROOT / 'chat/demo/app/build/outputs/apk/xuyinfang/release'
MATERIALS = {'logo.png', 'signing', '备案+软著资料 (叙音坊).md', '安卓截图'}
PACKAGE = 'com.xuyinfang.app'
IM_PACKAGE = 'com.sparuscorp.xuyinfangim'
CERTIFICATE = 'a91fe88accabec6d404da6f93e8f1494f52b12c617c142d91d6cee6f25dc82ff'
JDK = Path('/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home')
SDK = Path.home() / 'Library/Android/sdk'
KEYSTORE = Path.home() / '.config/xuyinfang/android-signing/xuyinfang-release.p12'
SERVICE = 'com.xuyinfang.app.android.release-keystore'
ALIAS = 'xuyinfang_release'
STORES = ('huawei', 'honor', 'xiaomi', 'oppo', 'vivo')


def check_channel(brand, channel):
    if brand == 'xuyinfang' and channel not in STORES:
        raise SystemExit('叙音坊 com.xuyinfang.app 仅限厂商渠道。通用版请使用 --brand xuyinfangim --channel universal。')
    if brand == 'xuyinfangim' and channel != 'universal':
        raise SystemExit('叙音坊IM com.sparuscorp.xuyinfangim 仅限 universal。厂商包请使用 --brand xuyinfang。')


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT).decode('utf-8')


def live_main():
    # A different checkout can push without updating this checkout's tracking ref.
    try:
        result = subprocess.run(
            ['git', 'ls-remote', '--exit-code', '--refs', 'origin', 'refs/heads/main'],
            cwd=ROOT, env={**os.environ, 'GIT_TERMINAL_PROMPT': '0'},
            stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            timeout=30, check=True)
    except (OSError, subprocess.SubprocessError):
        raise SystemExit('Cannot verify live origin/main. Check GitHub access and retry.') from None
    match = re.fullmatch(rb'([0-9a-f]{40})\trefs/heads/main\n?', result.stdout)
    if not match:
        raise SystemExit('Expected exactly one valid refs/heads/main from origin.')
    return match[1].decode('ascii')


def verify_checkout():
    if ROOT != SOURCE or Path(git('rev-parse', '--show-toplevel').strip()).resolve() != ROOT:
        raise SystemExit(f'Android build source must be {SOURCE}.')
    if git('remote', 'get-url', 'origin').strip() != ORIGIN:
        raise SystemExit('Android build origin is not the approved repository.')
    if git('branch', '--show-current').strip() != 'main':
        raise SystemExit('Android build checkout must be on main.')


def verify_source(commit):
    verify_checkout()
    if not re.fullmatch('[0-9a-f]{40}', commit):
        raise SystemExit('Pass the approved full 40-character published main commit with --commit.')
    if git('rev-parse', 'HEAD').strip() != commit:
        raise SystemExit('Android release checkout must be on main at the approved commit.')
    if any(entry and (entry[0].islower() or entry[0] == 'S') for entry in git('ls-files', '-v', '-z').split('\0')):
        raise SystemExit('Remove hidden Git index flags before the release build.')
    for entry in git('status', '--porcelain=v1', '-z', '--untracked-files=all').split('\0'):
        if not entry or entry == ' M .DS_Store':
            continue
        if entry.startswith('?? ') and entry[3:].split('/', 1)[0] in MATERIALS:
            continue
        raise SystemExit('Android release source contains changes or unexpected local files.')
    remote = live_main()
    if remote != commit:
        raise SystemExit(f'Local main {commit} differs from live origin/main {remote}. '
                         'Review and sync the checkout before building.')
    print(f'Release source verified: {ROOT} main = live origin/main = {remote}', flush=True)
    return remote


def file_hash(path):
    checksum = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            checksum.update(chunk)
    return checksum.hexdigest()


def release_dir(brand):
    return OUTPUT.parents[1] / brand / 'release'


def apk_stamp(brand='xuyinfang'):
    try:
        info = (release_dir(brand) / f'app-{brand}-release.apk').stat()
    except FileNotFoundError:
        return None
    return info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns


def run_gradle(command, cwd, env, brand='xuyinfang'):
    ran_r8 = False
    warnings = 0
    with subprocess.Popen(command, cwd=cwd, env=env, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, text=True, errors='replace') as process:
        for line in process.stdout:
            print(line, end='', flush=True)
            if line.strip() == f'> Task :app:minify{brand.capitalize()}ReleaseWithR8':
                ran_r8 = True
            if re.search(r'(?i)\b(?:warning|error)\b.*\bR8:|\bMissing class |Expected stack map table', line):
                warnings += 1
    if process.returncode:
        return process.returncode
    if not ran_r8:
        raise SystemExit('No fresh release R8 execution. Cached or skipped checks cannot certify an APK.')
    if warnings:
        raise SystemExit(f'R8 reported {warnings} diagnostics. Inspect the build log before releasing.')
    return 0


def record_artifact(commit, channel, remote, previous_stamp, previous_record, push_enabled, brand='xuyinfang'):
    check_channel(brand, channel)
    output = release_dir(brand)
    brand_file = ROOT / 'brands' / brand / 'brand.json'
    package, certificate = PACKAGE, CERTIFICATE
    if brand == 'baiyu':
        if channel != 'universal' or push_enabled:
            raise SystemExit('Baiyu requires universal without vendor push.')
        package = 'com.baiyu365.app'
        settings = json.loads(brand_file.read_bytes())['android']
        certificate = settings['releaseCertificateSha256']
    elif brand == 'xuyinfangim':
        package = IM_PACKAGE
    elif brand != 'xuyinfang':
        raise SystemExit('Unknown release brand.')
    metadata = json.loads((output / 'output-metadata.json').read_text())
    elements = metadata.get('elements', [])
    if (metadata.get('applicationId') != package or metadata.get('variantName') != brand + 'Release'
            or len(elements) != 1 or elements[0].get('outputFile') != f'app-{brand}-release.apk'):
        raise SystemExit('Unexpected Android release output identity.')
    apk = output / elements[0]['outputFile']
    tool_dirs = sorted((SDK / 'build-tools').iterdir(), reverse=True)
    tool_dir = next((directory for directory in tool_dirs if (directory / 'aapt').is_file()
                     and (directory / 'apksigner').is_file()), None)
    if tool_dir is None:
        raise SystemExit('Android SDK build tools are unavailable.')
    identity = subprocess.check_output([str(tool_dir / 'aapt'), 'dump', 'badging', str(apk)], text=True)
    expected = (f"package: name='{package}' versionCode='{elements[0]['versionCode']}' "
                f"versionName='{elements[0]['versionName']}'")
    if not identity.startswith(expected) or 'application-debuggable' in identity or any(
            os.environ.get(key, str(elements[0][field])) != str(elements[0][field])
            for key, field in [('VERSION_NAME', 'versionName'), ('VERSION_CODE', 'versionCode')]):
        raise SystemExit('APK identity or version mismatch.')
    manifest = subprocess.check_output([str(tool_dir / 'aapt'), 'dump', 'xmltree', str(apk), 'AndroidManifest.xml'], text=True)
    channel_key = re.escape(package.removesuffix('.app') + '.distribution.channel')
    field = re.search(r'="' + channel_key + r'"[^\n]*\n[^\n]*="([^"]+)"', manifest)
    if not field or field.group(1) != channel:
        raise SystemExit('APK channel does not match the requested release channel.')
    cert = subprocess.check_output([str(tool_dir / 'apksigner'), 'verify', '--print-certs', str(apk)],
                                   env={**os.environ, 'JAVA_HOME': str(JDK)}, text=True)
    if re.findall(r'certificate SHA-256 digest: ([0-9a-f]+)', cert) != [certificate]:
        raise SystemExit(f'APK was not signed with the expected {brand} certificate.')
    verify_push(apk, output.parents[2] / f'mapping/{brand}Release/configuration.txt', channel, push_enabled, tool_dir, package)
    record = dict(certificateSha256=certificate, commit=commit, originMain=remote, channel=channel, package=package,
                  versionName=elements[0]['versionName'], versionCode=elements[0]['versionCode'],
                  offlinePush=push_enabled, r8Checked=True, sha256=file_hash(apk), brand=brand,
                  brandConfigSha256=file_hash(brand_file))
    if brand == 'xuyinfangim':
        record['baseBrandConfigSha256'] = file_hash(ROOT / 'brands/xuyinfang/brand.json')
    encoded = (json.dumps(record, indent=2) + '\n').encode()
    # An up-to-date Gradle task may reuse an APK. Never assign it a different source.
    if previous_stamp == apk_stamp(brand) and previous_record != encoded:
        raise SystemExit('Unchanged APK lacks matching provenance. Run :app:packageRelease --rerun :app:assembleRelease.')
    if brand != 'xuyinfang':
        (output / f'{brand}-release-source.json').write_bytes(encoded)
        return
    # Preserve the old caller's output path only after the actual variant passes all checks.
    legacy = OUTPUT.parents[1] / 'release'
    legacy.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=legacy) as tmp:
        staged = Path(tmp) / 'app-release.apk'
        shutil.copyfile(apk, staged)
        if file_hash(staged) != record['sha256']:
            raise SystemExit('APK changed during export.')
        staged.replace(legacy / staged.name)
    elements[0]['outputFile'] = 'app-release.apk'
    (legacy / 'output-metadata.json').write_text(json.dumps(metadata, indent=2))
    (OUTPUT / 'xuyinfang-release-source.json').write_bytes(encoded)
    (legacy / 'xuyinfang-release-source.json').write_bytes(encoded)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--commit', required=True, help='Full SHA shared by local main and live origin/main.')
    parser.add_argument('--source-only', action='store_true', help='Verify the source against GitHub without building.')
    args, tasks = parser.parse_known_args()
    if args.source_only:
        verify_source(args.commit)
        return 0
    return build_signed(args.commit, 'xuyinfang', os.environ.get('XINGDUN_RELEASE_CHANNEL', 'universal'), tasks)


def build_signed(commit, brand, channel, tasks=()):
    check_channel(brand, channel)
    verify_source(commit)
    if '--dry-run' in tasks or '-m' in tasks:
        raise SystemExit('Gradle dry runs cannot certify an APK. Use --source-only to check the source.')
    allowed = {'testReleaseUnitTest', 'assembleRelease', 'packageRelease'}
    if any(t != '--rerun' and t.removeprefix(':app:') not in allowed for t in tasks):
        raise SystemExit(f'Only {brand.capitalize()} release tasks are allowed.')
    env = os.environ.copy()
    if brand in ('xuyinfang', 'xuyinfangim'):
        keystore, service, alias = KEYSTORE, SERVICE, ALIAS
        push_enabled = env.get('XINGDUN_OFFLINE_PUSH_ENABLED', 'true')
    elif brand == 'baiyu':
        if channel != 'universal' or env.get('XINGDUN_OFFLINE_PUSH_ENABLED', 'false') != 'false':
            raise SystemExit('Baiyu supports only universal releases without vendor push.')
        keystore = ROOT / 'brands/baiyu/private/baiyu-release.p12'
        service, alias = 'com.baiyu365.app.android.release-keystore', 'baiyu_release'
        push_enabled = 'false'
    else:
        raise SystemExit('Unknown release brand.')
    if not keystore.is_file() or not (JDK / 'bin/java').is_file():
        raise SystemExit('Missing local signing identity or JDK 17; see delivery materials.')
    result = subprocess.run(['security', 'find-generic-password', '-s', service,
                             '-a', alias, '-w'], capture_output=True, text=True)
    if result.returncode != 0 or not result.stdout.strip():
        raise SystemExit('Release password is unavailable in macOS Keychain.')
    password = result.stdout.strip()
    if push_enabled not in ('true', 'false'):
        raise SystemExit('XINGDUN_OFFLINE_PUSH_ENABLED must be true or false.')
    env.update(JAVA_HOME=str(JDK), ANDROID_HOME=str(SDK), ANDROID_SDK_ROOT=str(SDK),
               XINGDUN_RELEASE_CHANNEL=channel,
               XINGDUN_RELEASE_STORE_FILE=str(keystore),
               XINGDUN_RELEASE_STORE_PASSWORD=password,
               XINGDUN_RELEASE_KEY_ALIAS=alias,
               XINGDUN_RELEASE_KEY_PASSWORD=password)
    tasks = tasks or [':app:testReleaseUnitTest', ':app:assembleRelease']
    if not any(task.split(':')[-1] in ('assembleRelease', 'packageRelease') for task in tasks):
        raise SystemExit('Use :app:assembleRelease for a checked release APK or --source-only.')
    aliases = {name: name.replace('Release', brand.capitalize() + 'Release')
               for name in ('testReleaseUnitTest', 'assembleRelease', 'packageRelease')}
    tasks = [':app:' + aliases[t.split(':')[-1]] if t.split(':')[-1] in aliases else t for t in tasks]
    if brand == 'xuyinfang':
        (OUTPUT.parents[1] / 'release/xuyinfang-release-source.json').unlink(missing_ok=True)
    marker = release_dir(brand) / f'{brand}-release-source.json'
    previous_stamp = apk_stamp(brand)
    previous_record = marker.read_bytes() if marker.is_file() else None
    marker.unlink(missing_ok=True)
    # R8 diagnostics are emitted only when the shrinker actually runs.
    tasks.extend([f':app:minify{brand.capitalize()}ReleaseWithR8', '--rerun', '--no-build-cache'])
    command = ['./gradlew', '--no-daemon', '--max-workers=2', '--console=plain',
               '-Dorg.gradle.jvmargs=-Xmx3072m -Dfile.encoding=UTF-8',
               '-Pkotlin.compiler.execution.strategy=in-process',
               '-Pbrand=' + brand, '-PXINGDUN_RELEASE_CHANNEL=' + channel,
               '-PXINGDUN_HOME_ENABLED=true', '-PXINGDUN_OFFLINE_PUSH_ENABLED=' + push_enabled, *tasks]
    result = run_gradle(command, cwd=ROOT / 'chat/demo', env=env, brand=brand)
    if result != 0:
        return result
    remote = verify_source(commit)
    record_artifact(commit, channel, remote, previous_stamp, previous_record, push_enabled == 'true', brand)
    return 0

if __name__ == '__main__':
    sys.exit(main())
