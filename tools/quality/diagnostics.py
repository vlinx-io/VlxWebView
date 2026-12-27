#!/usr/bin/env python3
"""Run the three standalone protocol diagnostics scenarios; both prepare and execute require a granted global-acceptance lease."""
import argparse
import json
import logging
import re
import shutil
import sys
from pathlib import Path

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'tools/quality'))
from run import Evidence, digest, java_paths, require_lease, save, utc, snapshot


def main():
    logging.basicConfig(level=logging.INFO, format='%(asctime)s [%(levelname)-5s] [system] %(message)s', datefmt='%Y-%m-%d %H:%M:%S')
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--mode', choices=['prepare', 'execute'], required=True)
    p.add_argument('--java-home', required=True)
    p.add_argument('--lease-file', required=True)
    p.add_argument('--output', required=True)
    p.add_argument('--prepared-source', action='store_true', help='execute from an existing prepared copy-only snapshot without recopying the source tree')
    args = p.parse_args()
    require_lease(args.lease_file, 'global-acceptance')
    java, javac = java_paths(args.java_home)
    out = Path(args.output).resolve()
    state_file = out / 'prepared.json'
    if args.mode == 'prepare':
        if args.prepared_source:
            raise ValueError('prepared-source is only valid with execute')
        evidence = Evidence(out)
        version = evidence.command('java-version', [str(java), '-version'])
        vm_text = Path(version['log']).read_text()
        if version['exitCode'] or not re.search(r'version "17[.\"]', vm_text):
            raise ValueError('actual Java17 required')
        sources = sorted((ROOT / 'java/vlx-webview-core/src/main/java/io/vlinx/webview/protocol').glob('*.java'))
        sources = [s for s in sources if s.name not in ('HostChannel.java', 'Results.java')]
        sources += [ROOT / name for name in ('java/vlx-webview-core/src/main/java/io/vlinx/webview/FrameBuffer.java',
            'tools/quality/ProtocolProbe.java', 'tools/quality/ProtocolDiagnosticsProbe.java')]
        original = {str(s.relative_to(ROOT)): digest(s) for s in sources}
        source_dir = out / 'build/source'
        for s in sources:
            destination = source_dir / s.relative_to(ROOT)
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(s, destination)
        copied = {name: digest(source_dir / name) for name in original}
        after_copy = {name: digest(ROOT / name) for name in original}
        save(out / 'source-manifest.json', {'original': original, 'snapshot': copied, 'originalAfterCopy': after_copy})
        if copied != original or after_copy != original:
            raise ValueError('production source changed while copying')
        save(state_file, {'preparedUtc': utc(), 'sources': list(original), 'java': str(java), 'javac': str(javac),
            'vmOptions': ['-Xdump:none'] if 'OpenJ9' in vm_text else [], 'testsExecuted': 0, 'status': 'PREPARED_NOT_EXECUTED'})
        print('sourceSnapshotReady=true sourceCount=' + str(len(original)))
        return 0
    if (ROOT / 'target').resolve() not in out.parents:
        raise ValueError('isolated output below target required')
    if args.prepared_source:
        copied = json.loads((out / 'copy-only.json').read_text())
        if copied['state'] != 'SOURCE_ONLY_NOT_COMPILED_NOT_EXECUTED' or (out / 'commands.json').exists():
            raise ValueError('prepared output was already executed')
        state = {'java': str(java), 'javac': str(javac), 'sources': copied['dependencies']}
        if str(Path(copied['javaHome']).resolve()) != str(Path(args.java_home).resolve()):
            raise ValueError('prepared Java home changed')
    else:
        state = json.loads(state_file.read_text())
    if state['java'] != str(java) or state['javac'] != str(javac):
        raise ValueError('Java tools changed after preparation')
    if (out / 'result.json').exists():
        raise ValueError('execution result already exists; never overwrite evidence')
    manifest = json.loads((out / 'source-manifest.json').read_text())
    source_dir = out / 'build/source'
    if any(digest(source_dir / name) != sha for name, sha in manifest['snapshot'].items()):
        raise ValueError('prepared source snapshot changed')
    evidence = Evidence.__new__(Evidence)
    evidence.output = out
    evidence.commands = [] if args.prepared_source else json.loads((out / 'commands.json').read_text())
    if args.prepared_source:
        save(out / 'environment.json', snapshot())
        version = evidence.command('java-version', [str(java), '-version'])
        vm_text = Path(version['log']).read_text()
        if version['exitCode'] or not re.search(r'version "17[.\"]', vm_text):
            raise ValueError('actual Java17 required')
        state['vmOptions'] = ['-Xdump:none'] if 'OpenJ9' in vm_text else []
    classes = out / 'build/classes'
    classes.mkdir(parents=True, exist_ok=False)
    compiled = evidence.command('javac-diagnostics', [str(javac), '--release', '17', '-d', str(classes)] +
        [str(source_dir / name) for name in state['sources']])
    runtime = None
    cases, counts = [], None
    if compiled['exitCode'] == 0:
        runtime = evidence.command('java-diagnostics', [str(java), '-Xmx256m', *state['vmOptions'], '-cp', str(classes),
            'io.vlinx.webview.quality.ProtocolDiagnosticsProbe'], cwd=out)
        text = Path(runtime['log']).read_text()
        cases = [{'case': name, 'status': status, 'durationMs': int(ms)} for name, status, ms in
            re.findall(r'case=(\S+) status=(PASS|FAIL|UNVERIFIED) durationMs=(\d+)', text)]
        summary = re.findall(r'event=summary passed=(\d+) failed=(\d+) unverified=(\d+)', text)
        counts = [int(n) for n in summary[-1]] if summary else None
    snapshot_changes = [name for name, sha in manifest['snapshot'].items() if digest(source_dir / name) != sha]
    working_changes = [name for name, sha in manifest['original'].items() if digest(ROOT / name) != sha]
    failed = compiled['exitCode'] != 0 or (runtime and runtime['exitCode'] not in (0, 2)) or snapshot_changes
    passed = runtime and runtime['exitCode'] == 0 and counts == [3, 0, 0] and len(cases) == 3
    status = 'FAIL' if failed else 'PASS_DIAGNOSTICS' if passed else 'UNVERIFIED'
    save(out / 'result.json', {'status': status, 'commands': evidence.commands, 'counts': counts, 'cases': cases,
        'runtimeTestsExecuted': len(cases), 'snapshotChangesDuringRun': snapshot_changes, 'workingTreeChangesDuringRun': working_changes,
        'vmOptions': state['vmOptions'], 'boundary': 'existing three production ControlChannel diagnostics scenarios, no original33 rerun, no CEF',
        'artifacts': {str(s.relative_to(out)): digest(s) for s in classes.rglob('*') if s.is_file()},
        'runnerSha256': digest(__file__)})
    return 0 if passed and not failed else 1 if failed else 2


if __name__ == '__main__':
    try:
        sys.exit(main())
    except (ValueError, OSError, KeyError) as error:
        logging.getLogger('vlxwebview.quality').error('event=diagnostics status=UNVERIFIED reason=%s', error, exc_info=True)
        sys.exit(2)
