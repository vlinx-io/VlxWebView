#!/usr/bin/env python3
"""Exercise the Unix launcher with isolated Maven/JVM stand-ins; no Java or UI starts."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


LAUNCHER = Path(__file__).resolve().with_name('manual-test.sh')
MOCK = '''#!/usr/bin/env python3
import json, os, sys
from pathlib import Path
with open(os.environ['LAUNCHER_EVENTS'], 'a') as stream:
    stream.write(json.dumps({'command': Path(sys.argv[0]).name, 'path': sys.argv[0],
        'argv': sys.argv[1:], 'cwd': os.getcwd(), 'JAVA_HOME': os.environ.get('JAVA_HOME')})+'\\n')
sys.exit(int(os.environ.get('MOCK_MAVEN_EXIT' if Path(sys.argv[0]).name == 'mvn' else 'MOCK_JAVA_EXIT', '0')))
'''


class ManualTestLauncher(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix='\u4e2d\u6587 launch & ')
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        (self.root / 'tools').mkdir()
        (self.root / 'java').mkdir()
        self.script = self.root / 'tools/manual-test.sh'
        shutil.copyfile(LAUNCHER, self.script)
        self.bin = self.root / 'mock-bin'
        self.bin.mkdir()
        for name in ('mvn', 'java'):
            self.executable(self.bin / name, MOCK)
        self.java_home = self.root / 'Java 17 \u4e2d\u6587 & dir'
        (self.java_home / 'bin').mkdir(parents=True)
        self.executable(self.java_home / 'bin/java', MOCK)
        self.host = self.root / '\u4e2d\u6587 host (test) & vlxhost'
        self.executable(self.host, '#!/bin/sh\nexit 98\n')
        self.events_file = self.root / 'events.jsonl'
        self.env = dict(os.environ, PATH=str(self.bin) + os.pathsep + os.environ['PATH'],
            JAVA_HOME=str(self.java_home), VLXWEBVIEW_HOST=str(self.host),
            LAUNCHER_EVENTS=str(self.events_file))

    @staticmethod
    def executable(path, body):
        path.write_text(body)
        path.chmod(0o700)

    def launch(self, *args, **overrides):
        env = {**self.env, **overrides}
        done = subprocess.run(['zsh', str(self.script), *args], env=env,
            capture_output=True, text=True, timeout=10)
        events = [json.loads(line) for line in self.events_file.read_text().splitlines()] if self.events_file.exists() else []
        return done, events

    def test_java_home_used_for_runtime_and_arguments_preserved(self):
        done, events = self.launch('--smoke', '\u62a5\u544a space & arg')
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertEqual([e['command'] for e in events], ['mvn', 'java'])
        self.assertEqual(events[1]['path'], str(self.java_home / 'bin/java'))
        self.assertIn('-Dvlxwebview.host=' + str(self.host), events[1]['argv'])
        self.assertEqual(events[1]['argv'][-2:], ['--smoke', '\u62a5\u544a space & arg'])
        self.assertEqual(Path(events[0]['cwd']).resolve(), (self.root / 'java').resolve())
        self.assertEqual(events[0]['JAVA_HOME'], str(self.java_home))

    def test_empty_java_home_uses_path_java(self):
        done, events = self.launch(JAVA_HOME='')
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertEqual(events[-1]['path'], str(self.bin / 'java'))

    def test_invalid_java_home_fails_before_compile(self):
        done, events = self.launch(JAVA_HOME=str(self.root / 'missing \u4e2d\u6587 JDK'))
        self.assertEqual(done.returncode, 2)
        self.assertEqual(events, [])

    def test_maven_failure_preserves_exit_and_does_not_launch_jvm(self):
        done, events = self.launch(MOCK_MAVEN_EXIT='7')
        self.assertEqual(done.returncode, 7)
        self.assertEqual([e['command'] for e in events], ['mvn'])

    def test_jvm_failure_preserves_exit(self):
        done, events = self.launch(MOCK_JAVA_EXIT='31')
        self.assertEqual(done.returncode, 31)
        self.assertEqual([e['command'] for e in events], ['mvn', 'java'])

    def test_missing_host_fails_before_compile(self):
        done, events = self.launch(VLXWEBVIEW_HOST=str(self.root / 'missing \u5bbf\u4e3b'))
        self.assertEqual(done.returncode, 2)
        self.assertEqual(events, [])


if __name__ == '__main__':
    unittest.main(verbosity=2)
