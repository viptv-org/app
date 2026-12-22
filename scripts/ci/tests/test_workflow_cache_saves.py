import re
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[3]
WORKFLOW_DIR = ROOT / '.github/workflows'

PULL_REQUEST_EVENTS = ('pull_request', 'pull_request_target')
BLOCK_MARKERS = ('>', '>-', '|', '|-', '>+', '|+')

STEP_SAVERS = (
    ('actions/cache/save@', lambda step: True),
    ('actions/cache@', lambda step: True),
    ('gradle/actions/setup-gradle@', lambda step: not read_only_on_pull_request(step['with'].get('cache-read-only', ''))),
    ('msys2/setup-msys2@', lambda step: True),
    ('actions/setup-go@', lambda step: step['with'].get('cache', 'true') != 'false'),
    ('actions/setup-java@', lambda step: 'cache' in step['with']),
    ('actions/setup-python@', lambda step: 'cache' in step['with']),
    ('actions/setup-node@', lambda step: 'cache' in step['with']),
)

PULL_REQUEST_SAVES = {
    ('app-checks.yml', 'Save exact desktop natives'):
        'the key hashes the native inputs, so the entry only serves the pull request that wrote '
        'it, and a miss rebuilds the engine and the torrent worker on every push',
}


def indent_of(line):
    return len(line) - len(line.lstrip(' '))


def skip_blank(lines, index):
    while index < len(lines) and (not lines[index].strip() or lines[index].lstrip().startswith('#')):
        index += 1
    return index


def read_mapping(lines, index, indent):
    values = {}
    while index < len(lines):
        line = lines[index]
        if not line.strip() or line.lstrip().startswith('#'):
            index += 1
            continue
        current = indent_of(line)
        if current < indent:
            break
        if current > indent:
            raise ValueError(f'line {index + 1} is indented past its key: {line.strip()}')
        key, separator, value = line.strip().partition(':')
        if not separator:
            break
        index += 1
        value = value.strip()
        if value in BLOCK_MARKERS:
            collected = []
            while index < len(lines) and (not lines[index].strip() or indent_of(lines[index]) > current):
                if lines[index].strip():
                    collected.append(lines[index].strip())
                index += 1
            values[key] = (' ' if value.startswith('>') else '\n').join(collected)
            continue
        if value:
            values[key] = value
            continue
        nested = {}
        candidate = skip_blank(lines, index)
        if candidate < len(lines) and indent_of(lines[candidate]) > current:
            nested, index = read_mapping(lines, candidate, indent_of(lines[candidate]))
        values[key] = nested
    return values, index


def read_step(lines, index, indent):
    step = {'name': '', 'uses': '', 'if': '', 'with': {}, 'line': index + 1}
    text = lines[index].strip()[2:]
    index += 1
    if ':' in text:
        key, _, value = text.partition(':')
        value = value.strip()
        scope = indent if value in BLOCK_MARKERS else None
        step[key] = value or {}
        if scope is not None:
            collected = []
            while index < len(lines) and (not lines[index].strip() or indent_of(lines[index]) > scope):
                if lines[index].strip():
                    collected.append(lines[index].strip())
                index += 1
            step[key] = (' ' if value.startswith('>') else '\n').join(collected)
    candidate = skip_blank(lines, index)
    if candidate < len(lines) and indent_of(lines[candidate]) > indent:
        keys, index = read_mapping(lines, candidate, indent_of(lines[candidate]))
        for key, value in keys.items():
            step[key] = value
    return step, index


def read_steps(lines, index, indent):
    steps = []
    index = skip_blank(lines, index)
    while index < len(lines):
        line = lines[index]
        current = indent_of(line)
        if current < indent:
            break
        if current > indent or not line.strip().startswith('- '):
            raise ValueError(f'line {index + 1} is not a step: {line.strip()}')
        step, index = read_step(lines, index, current)
        steps.append(step)
        index = skip_blank(lines, index)
    return steps


def workflow_steps(text):
    lines = text.splitlines()
    steps = []
    job = ''
    for index, line in enumerate(lines):
        job_match = re.fullmatch(r'  ([A-Za-z0-9_-]+):\s*', line)
        if job_match:
            job = job_match.group(1)
        if re.fullmatch(r'\s*steps:\s*', line):
            steps.extend(dict(step, job=job) for step in read_steps(lines, index + 1, indent_of(line) + 2))
    return steps


def triggers(text):
    lines = text.splitlines()
    for index, line in enumerate(lines):
        match = re.fullmatch(r'on:(.*)', line)
        if not match:
            continue
        inline = match.group(1).strip()
        if inline:
            return {part.strip() for part in inline.strip('[]').split(',') if part.strip()}
        events = set()
        for nested in lines[index + 1:]:
            if not nested.strip() or nested.lstrip().startswith('#'):
                continue
            if indent_of(nested) == 0:
                break
            if indent_of(nested) == 2:
                events.add(nested.strip().partition(':')[0])
        return events
    return set()


def read_only_on_pull_request(value):
    return value.strip().replace(' ', '') in ('true', "${{github.event_name=='pull_request'}}")


EVENT_NAME_IS = re.compile(r"github\.event_name == '([a-z_]+)'")


def excluded_events(condition):
    excluded = {event for event in PULL_REQUEST_EVENTS if f"github.event_name != '{event}'" in condition}
    named = EVENT_NAME_IS.findall(condition)
    if named:
        excluded |= set(PULL_REQUEST_EVENTS) - set(named)
    if "github.ref == 'refs/heads/" in condition:
        excluded |= set(PULL_REQUEST_EVENTS)
    return excluded


def saves_on_pull_request(step, events):
    rule = next((rule for action, rule in STEP_SAVERS if step['uses'].startswith(action)), None)
    if rule is None or not rule(step):
        return False
    return bool((set(events) & set(PULL_REQUEST_EVENTS)) - excluded_events(str(step['if'])))


def cache_key(step):
    return str(step['with'].get('key', ''))


def workflows():
    return sorted(path for path in WORKFLOW_DIR.iterdir() if path.suffix in ('.yml', '.yaml'))


class WorkflowParsingTest(unittest.TestCase):
    def test_steps_keep_keys_conditions_and_block_scalars(self):
        steps = workflow_steps(
            'jobs:\n'
            '  build:\n'
            '    steps:\n'
            '      - uses: actions/cache/save@v6\n'
            "        if: >-\n"
            "          always() && steps.natives.outputs.cache-hit != 'true'\n"
            "          && github.event_name != 'pull_request'\n"
            '        with:\n'
            '          path: |\n'
            '            first\n'
            '            second\n'
            '          key: exact-${{ runner.os }}\n'
            '      - run: |\n'
            '          uses: not-a-step\n'
            '      - name: Last\n')
        self.assertEqual(3, len(steps))
        self.assertEqual('build', steps[0]['job'])
        self.assertEqual('actions/cache/save@v6', steps[0]['uses'])
        self.assertIn("github.event_name != 'pull_request'", steps[0]['if'])
        self.assertEqual('exact-${{ runner.os }}', steps[0]['with']['key'])
        self.assertEqual(2, len(steps[0]['with']['path'].splitlines()))
        self.assertEqual('uses: not-a-step', steps[1]['run'])
        self.assertEqual('Last', steps[2]['name'])

    def test_triggers_are_read_from_the_on_block(self):
        self.assertEqual({'pull_request', 'push'}, triggers(
            'on:\n  pull_request:\n    branches: [edge]\n  push:\n    branches: [edge]\npermissions:\n  contents: read\n'))
        self.assertEqual({'workflow_dispatch'}, triggers('on:\n  workflow_dispatch:\n    inputs:\n      x:\n        type: string\n'))
        self.assertEqual({'push', 'schedule'}, triggers('on: [push, schedule]\n'))
        self.assertEqual(set(), triggers('permissions:\n  contents: read\n'))

    def test_this_repository_parses(self):
        parsed = {path.name: (triggers(path.read_text()), workflow_steps(path.read_text())) for path in workflows()}
        self.assertIn('pull_request', parsed['app-checks.yml'][0])
        self.assertIn('pull_request', parsed['ios-simulator.yml'][0])
        self.assertNotIn('pull_request', parsed['app-real-player.yml'][0])
        self.assertTrue(any(step['with'].get('cache-read-only') for _, steps in parsed.values() for step in steps))


class SaveRuleTest(unittest.TestCase):
    def step(self, uses, condition='', **inputs):
        return {'name': '', 'uses': uses, 'if': condition, 'with': inputs}

    def test_read_only_expressions_are_accepted_exactly(self):
        self.assertTrue(read_only_on_pull_request('true'))
        self.assertTrue(read_only_on_pull_request("${{ github.event_name == 'pull_request' }}"))
        self.assertFalse(read_only_on_pull_request(''))
        self.assertFalse(read_only_on_pull_request('${{ github.event.pull_request.head.repo.full_name != github.repository }}'))
        self.assertFalse(read_only_on_pull_request('false'))

    def test_saving_steps_are_recognised(self):
        events = {'pull_request', 'push'}
        for step in (self.step('actions/cache/save@v6'), self.step('actions/cache@v6'),
                     self.step('gradle/actions/setup-gradle@v4'), self.step('msys2/setup-msys2@v2'),
                     self.step('actions/setup-go@v7'), self.step('actions/setup-java@v6', cache='gradle')):
            self.assertTrue(saves_on_pull_request(step, events), step['uses'])
        for step in (self.step('actions/checkout@v7'), self.step('actions/cache/restore@v6'),
                     self.step('gradle/actions/setup-gradle@v4', **{'cache-read-only': 'true'}),
                     self.step('actions/setup-java@v6'), self.step('actions/setup-go@v7', cache='false')):
            self.assertFalse(saves_on_pull_request(step, events), step['uses'])

    def test_conditions_that_bar_pull_requests_are_recognised(self):
        events = {'pull_request', 'push'}
        for condition in ("github.event_name != 'pull_request'",
                          "always() && github.event_name != 'pull_request' && steps.cache.outputs.cache-hit != 'true'",
                          "github.event_name == 'push'",
                          "github.ref == 'refs/heads/main' && steps.cache.outputs.cache-hit != 'true'"):
            self.assertFalse(saves_on_pull_request(self.step('actions/cache/save@v6', condition), events), condition)
        self.assertTrue(saves_on_pull_request(self.step('actions/cache/save@v6', "github.event_name != 'pull_request'"),
                                              {'pull_request_target', 'push'}))
        self.assertFalse(saves_on_pull_request(self.step('actions/cache/save@v6'), {'push', 'schedule'}))


class WorkflowCacheSaveTest(unittest.TestCase):
    def pull_request_saving_steps(self):
        found = []
        for path in workflows():
            text = path.read_text()
            events = triggers(text)
            for step in workflow_steps(text):
                if saves_on_pull_request(step, events):
                    found.append((path.name, step))
        return found

    def test_pull_requests_only_restore_caches(self):
        offenders = [
            f'{name}: {step["job"]} / {step["name"] or step["uses"]} (line {step["line"]}) saves {cache_key(step) or step["uses"]}'
            for name, step in self.pull_request_saving_steps()
            if (name, step['name']) not in PULL_REQUEST_SAVES
        ]
        self.assertEqual([], offenders, 'Pull request runs must only restore caches:\n' + '\n'.join(offenders))

    def test_every_exception_still_saves_and_keys_on_its_inputs(self):
        saving = {(name, step['name']): step for name, step in self.pull_request_saving_steps()}
        for (name, step_name), reason in PULL_REQUEST_SAVES.items():
            self.assertIn((name, step_name), saving, f'{name}: {step_name} no longer saves on a pull request')
            self.assertTrue(saving[(name, step_name)]['uses'].startswith('actions/cache/save@'),
                            f'{name}: {step_name} must save with an explicit step, not a restore-and-save action')
            self.assertNotRegex(cache_key(saving[(name, step_name)]), r'github\.(sha|run_id|run_number)\b',
                                f'{name}: {step_name} keys on the run instead of its inputs')
            self.assertGreater(len(reason.split()), 8, f'{name}: {step_name} needs a written reason')


if __name__ == '__main__':
    unittest.main()
