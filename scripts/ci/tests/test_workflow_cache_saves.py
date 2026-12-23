import re
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[3]
WORKFLOW_DIR = ROOT / '.github/workflows'
ACTION_DIR = ROOT / '.github/actions'

BLOCK_MARKERS = ('>', '>-', '|', '|-', '>+', '|+')

BRANCH_CACHE_GUARD = "(github.ref == 'refs/heads/edge' || github.ref == 'refs/heads/main')"
BRANCH_CACHE_READ_ONLY = "${{ github.ref != 'refs/heads/edge' && github.ref != 'refs/heads/main' }}"
CACHED_REFS = ('refs/heads/edge', 'refs/heads/main')
REF_EQUALS = re.compile(r"github\.ref == '([^']*)'")

CACHE_SWITCHES = {
    'actions/cache/save@': lambda inputs: False,
    'actions/cache@': lambda inputs: False,
    'gradle/actions/setup-gradle@': lambda inputs: read_only_off_edge_and_main(inputs.get('cache-read-only', '')),
    'msys2/setup-msys2@': lambda inputs: cached_on_edge_or_main_only(inputs.get('cache', '')),
    'actions/setup-go@': lambda inputs: inputs.get('cache', 'true').strip() == 'false'
                                       or cached_on_edge_or_main_only(inputs.get('cache', '')),
    'actions/setup-java@': lambda inputs: 'cache' not in inputs,
    'actions/setup-python@': lambda inputs: 'cache' not in inputs,
    'actions/setup-node@': lambda inputs: 'cache' not in inputs,
}

STEP_SAVERS = (
    ('actions/cache/save@', lambda step: True),
    ('actions/cache@', lambda step: True),
    ('gradle/actions/setup-gradle@', lambda step: True),
    ('msys2/setup-msys2@', lambda step: True),
    ('actions/setup-go@', lambda step: True),
    ('actions/setup-java@', lambda step: True),
    ('actions/setup-python@', lambda step: True),
    ('actions/setup-node@', lambda step: True),
)

SAVE_EXCEPTIONS = {
    ('app-checks.yml', 'Save exact desktop natives'):
        'the key hashes the native inputs, so the entry only serves the ref that wrote it, and a '
        'miss rebuilds the engine and the torrent worker',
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


def normalized(expression):
    return re.sub(r'\s+', '', str(expression)).replace('${{', '').replace('}}', '')


def read_only_off_edge_and_main(value):
    return normalized(value) in ('true', normalized(BRANCH_CACHE_READ_ONLY))


def without_parens(text):
    return re.sub(r'[()]', '', normalized(text))


def cached_on_edge_or_main_only(value):
    return without_parens(value) == without_parens(BRANCH_CACHE_GUARD)


def saves_cache(step):
    return next((action for action, _ in STEP_SAVERS if step['uses'].startswith(action)), None) is not None


def writes_cache_off_edge_and_main(step):
    if not saves_cache(step):
        return False
    action = next(action for action, _ in STEP_SAVERS if step['uses'].startswith(action))
    if CACHE_SWITCHES[action](step['with']):
        return False
    return not saves_only_on_edge_or_main(step)


def is_cached_ref_guard(condition):
    text = condition.strip()
    while text.startswith('(') and text.endswith(')'):
        text = text[1:-1].strip()
    refs = set(REF_EQUALS.findall(text))
    if not refs or not refs <= set(CACHED_REFS):
        return False
    rest = REF_EQUALS.sub('', text).replace('||', '').replace('(', '').replace(')', '')
    return not rest.strip()


def saves_only_on_edge_or_main(step):
    return any(is_cached_ref_guard(term) for term in str(step['if']).split('&&'))


def cache_key(step):
    return str(step['with'].get('key', ''))


def workflows():
    return sorted(path for path in WORKFLOW_DIR.iterdir() if path.suffix in ('.yml', '.yaml'))


def composite_actions():
    return sorted(ACTION_DIR.glob('*/action.yml'))


def scanned_files():
    return workflows() + composite_actions()


class WorkflowParsingTest(unittest.TestCase):
    def test_steps_keep_keys_conditions_and_block_scalars(self):
        steps = workflow_steps(
            'jobs:\n'
            '  build:\n'
            '    steps:\n'
            '      - uses: actions/cache/save@v6\n'
            '        if: >-\n'
            "          always() && steps.natives.outputs.cache-hit != 'true'\n"
            "          && (github.ref == 'refs/heads/edge' || github.ref == 'refs/heads/main')\n"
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
        self.assertTrue(saves_only_on_edge_or_main(steps[0]))
        self.assertEqual('exact-${{ runner.os }}', steps[0]['with']['key'])
        self.assertEqual(2, len(steps[0]['with']['path'].splitlines()))
        self.assertEqual('uses: not-a-step', steps[1]['run'])
        self.assertEqual('Last', steps[2]['name'])

    def test_this_repository_parses(self):
        parsed = {path.name: workflow_steps(path.read_text()) for path in workflows()}
        self.assertTrue(any(step['with'].get('cache-read-only') for step in parsed['app-checks.yml']))
        self.assertTrue(any(step['uses'].startswith('gradle/actions/setup-gradle@') for step in parsed['ios-simulator.yml']))
        self.assertTrue(any(step['uses'].startswith('actions/cache/save@') for step in parsed['android-release.yml']))


class SaveRuleTest(unittest.TestCase):
    def step(self, uses, condition='', **inputs):
        return {'name': '', 'uses': uses, 'if': condition, 'with': inputs}

    def test_read_only_expressions_are_accepted_exactly(self):
        self.assertTrue(read_only_off_edge_and_main(BRANCH_CACHE_READ_ONLY))
        self.assertTrue(read_only_off_edge_and_main(BRANCH_CACHE_READ_ONLY.replace(' ', '')))
        self.assertTrue(read_only_off_edge_and_main('true'))
        self.assertFalse(read_only_off_edge_and_main(''))
        self.assertFalse(read_only_off_edge_and_main('${{ github.event_name == \'pull_request\' }}'))
        self.assertFalse(read_only_off_edge_and_main('${{ github.ref_name != github.event.repository.default_branch }}'))
        self.assertFalse(read_only_off_edge_and_main('false'))

    def test_saving_steps_are_recognised(self):
        for step in (self.step('actions/cache/save@v6'), self.step('actions/cache@v6'),
                     self.step('gradle/actions/setup-gradle@v4'), self.step('msys2/setup-msys2@v2'),
                     self.step('actions/setup-go@v7')):
            self.assertTrue(saves_cache(step), step['uses'])
            self.assertTrue(writes_cache_off_edge_and_main(step), step['uses'])
        for step in (self.step('actions/checkout@v7'), self.step('actions/cache/restore@v6'),
                     self.step('gradle/actions/setup-gradle@v4', **{'cache-read-only': BRANCH_CACHE_READ_ONLY}),
                     self.step('gradle/actions/setup-gradle@v4', **{'cache-read-only': 'true'}),
                     self.step('msys2/setup-msys2@v2', cache=f"${{{{ {BRANCH_CACHE_GUARD} }}}}"),
                     self.step('actions/setup-go@v7', cache='false')):
            self.assertFalse(saves_cache(step) and writes_cache_off_edge_and_main(step), step['uses'])

    def test_only_edge_and_main_guards_are_recognised(self):
        for condition in (BRANCH_CACHE_GUARD,
                          f"{BRANCH_CACHE_GUARD} && steps.cache.outputs.cache-hit != 'true'",
                          "always() && github.ref == 'refs/heads/main'",
                          "github.ref == 'refs/heads/main' && steps.konan.outputs.cache-hit != 'true'"):
            self.assertTrue(saves_only_on_edge_or_main(self.step('actions/cache/save@v6', condition)), condition)
        self.assertTrue(saves_only_on_edge_or_main(
            self.step('actions/cache/save@v6', "(github.ref == 'refs/heads/main' || github.ref == 'refs/heads/edge')")))
        for condition in ('', "github.event_name != 'pull_request'", "github.ref_name == 'edge'",
                          "github.ref == 'refs/heads/main' || github.event_name == 'workflow_dispatch'",
                          "always() && (github.ref == 'refs/heads/main' || github.event_name == 'workflow_dispatch')",
                          "github.ref == 'refs/heads/fix/1234'", "github.ref != 'refs/heads/fix/1234'",
                          "github.event_name == 'push' && github.ref_name == 'edge'"):
            self.assertFalse(saves_only_on_edge_or_main(self.step('actions/cache/save@v6', condition)), condition)


class WorkflowCacheSaveTest(unittest.TestCase):
    def saving_steps(self):
        return [(path.name, step) for path in scanned_files()
                for step in workflow_steps(path.read_text()) if saves_cache(step)]

    def test_no_workflow_writes_a_cache_off_edge_or_main(self):
        offenders = [
            f'{name}: {step["job"]} / {step["name"] or step["uses"]} (line {step["line"]}) saves '
            f'{cache_key(step) or step["uses"]}'
            for name, step in self.saving_steps()
            if writes_cache_off_edge_and_main(step) and (name, step['name']) not in SAVE_EXCEPTIONS
        ]
        self.assertEqual([], offenders, f'Write caches only on edge or main ({BRANCH_CACHE_GUARD}), '
                                        'with a ref guard or the cache switch of the action:\n' + '\n'.join(offenders))

    def test_every_exception_still_saves_and_keys_on_its_inputs(self):
        saving = {(name, step['name']): step for name, step in self.saving_steps()}
        for (name, step_name), reason in SAVE_EXCEPTIONS.items():
            self.assertIn((name, step_name), saving, f'{name}: {step_name} no longer saves a cache')
            self.assertTrue(saving[(name, step_name)]['uses'].startswith('actions/cache/save@'),
                            f'{name}: {step_name} must save with an explicit step, not a restore-and-save action')
            self.assertNotRegex(cache_key(saving[(name, step_name)]), r'github\.(sha|run_id|run_number)\b',
                                f'{name}: {step_name} keys on the run instead of its inputs')
            self.assertGreater(len(reason.split()), 8, f'{name}: {step_name} needs a written reason')


if __name__ == '__main__':
    unittest.main()
