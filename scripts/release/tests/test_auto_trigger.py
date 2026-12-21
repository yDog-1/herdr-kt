import os
from pathlib import Path
import subprocess
import tempfile
import unittest

import yaml

ROOT = Path(__file__).resolve().parents[3]
WORKFLOW = ROOT / '.github/workflows/release-auto-trigger.yml'


def git(*args, cwd):
    return subprocess.check_output(['git', *args], cwd=cwd, text=True).strip()


class AutoTriggerTest(unittest.TestCase):
    def test_routing_and_validation(self):
        self.assertTrue(WORKFLOW.exists(), 'tag-push release dispatcher is missing')
        workflow = yaml.load(WORKFLOW.read_text(), Loader=yaml.BaseLoader)
        self.assertEqual(workflow['on'], {'push': {'tags': ['v0.[0-9]+.[0-9]+']}})
        job = workflow['jobs']['dispatch']
        self.assertEqual(
            job['if'],
            "github.repository == 'yDog-1/herdr-kt' && github.event.created "
            "&& !github.event.deleted && github.run_attempt == 1",
        )
        self.assertEqual(job['permissions'], {'actions': 'write'})
        validation, dispatch = job['steps']
        self.assertNotIn('GH_TOKEN', validation.get('env', {}))
        self.assertEqual(dispatch['env'].get('GH_TOKEN'), '${{ github.token }}')
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            git('init', '-q', '--object-format=sha1', '-b', 'main', cwd=path)
            git('config', 'user.email', 'test@example.org', cwd=path)
            git('config', 'user.name', 'Test', cwd=path)
            git('commit', '--allow-empty', '-qm', 'first', cwd=path)
            first = git('rev-parse', 'HEAD', cwd=path)
            git('tag', '-a', 'v0.1.0', '-m', 'release', cwd=path)
            git('commit', '--allow-empty', '-qm', 'second', cwd=path)
            tip = git('rev-parse', 'HEAD', cwd=path)
            git('tag', 'v0.1.1', cwd=path)
            for tag in ('v0.1.3', 'v0.01.3', 'v0.1.3-alpha'):
                git('tag', '-a', tag, '-m', 'release', cwd=path)
            tag_object = git('rev-parse', 'v0.1.3', cwd=path)
            cases = [
                ('v0.1.0', first, False),
                ('v0.1.1', tip, False),
                ('v0.1.2', tip, False),
                ('v0.01.3', tip, False),
                ('v0.1.3-alpha', tip, False),
                ('v0.1.3', first, False),
                ('v0.1.3', tip, True),
                ('v0.1.3', tag_object, True),
            ]
            for tag, sha, valid in cases:
                with self.subTest(tag=tag, sha=sha):
                    env = os.environ | {
                        'RELEASE_REMOTE': str(path), 'RELEASE_TAG': tag, 'GITHUB_SHA': sha,
                    }
                    result = subprocess.run(
                        ['bash', '-e', '-o', 'pipefail', '-c', validation['run']],
                        env=env, capture_output=True, text=True,
                    )
                    self.assertEqual(result.returncode == 0, valid, result.stderr)
            fake = path / 'gh'
            fake.write_text('#!/bin/sh\nprintf "%s\\n" "$@" > "$GH_LOG"\n')
            fake.chmod(0o755)
            env = os.environ | {
                'PATH': str(path) + ':' + os.environ['PATH'], 'GH_LOG': str(path / 'log'),
                'GH_TOKEN': 'test', 'GITHUB_REPOSITORY': 'yDog-1/herdr-kt',
                'RELEASE_TAG': 'v0.1.3',
            }
            subprocess.run(
                ['bash', '-e', '-o', 'pipefail', '-c', dispatch['run']], env=env, check=True,
            )
            self.assertEqual(
                (path / 'log').read_text().splitlines(),
                ['workflow', 'run', 'release.yml', '--repo', 'yDog-1/herdr-kt',
                 '--ref', 'main', '-f', 'tag=v0.1.3'],
            )


if __name__ == '__main__':
    unittest.main()
