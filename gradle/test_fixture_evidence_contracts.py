"""Pure evidence controls without loading SDKs, staging any fixture or running Forge."""
import contextlib
import importlib.util
import io
from pathlib import Path
import sys
import unittest
from unittest.mock import patch
import zipfile


def load(name, filename):
    spec = importlib.util.spec_from_file_location(name, Path(__file__).with_name(filename))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


GLM = load('fixture_glm', 'prepare-fixture-glm.py')
WORLD = load('fixture_world', 'verify-world-fixture.py')


class EvidenceContracts(unittest.TestCase):
    def test_loot_index_extension_must_be_literal(self):
        data = io.BytesIO()
        with zipfile.ZipFile(data, 'w') as archive:
            archive.writestr('data/forge/loot_modifiers/global_loot_modifiers.json', '{"entries": ["test:actual"]}')
            archive.writestr('data/forge/loot_modifiers/global_loot_modifiersXjson', 'not json')
        indexes = GLM.components(data.getvalue(), 'test:archive', 'memory')[0]['indexes']
        self.assertEqual([['test:actual']], [row['entries'] for row in indexes])

    def test_missing_fixture_arguments_are_usage_errors_before_io(self):
        for module, args, needs in ((GLM, [], '--output'), (GLM, ['--bindings', 'b', '--root', 'r'], '--profile'),
                                    (WORLD, ['--pin-proof', 'not-created.json'], '--deep-void-archive')):
            diagnostics = io.StringIO()
            with patch.object(sys, 'argv', ['fixture', *args]), contextlib.redirect_stderr(diagnostics):
                with self.assertRaises(SystemExit) as failure:
                    module.main()
            self.assertEqual(2, failure.exception.code)
            self.assertIn(needs, diagnostics.getvalue())

    def test_verify_keeps_bindings_and_root_without_preparation_options(self):
        with patch.object(sys, 'argv', ['fixture', '--verify', 'manifest', '--bindings', 'bindings', '--root', 'root']), \
                patch.object(GLM, 'verify', return_value={'profile': 'test', 'projection': {'ordered_ids': []}}) as verify, \
                contextlib.redirect_stdout(io.StringIO()):
            GLM.main()
        verify.assert_called_once_with(Path('manifest'), Path('bindings'), Path('root'))
    def test_effective_minecraft_sdk_is_an_exact_match(self):
        WORLD.require_minecraft_sdk('1.20.1', '[1.20.1]')
        for selected, required in (('1.20.10', '[1.20.1]'), ('# minecraft_version=1.20.1', '[1.20.1]'),
                                   ('1.20.1', '[1.20.1,)'), ('1.21', '[1.20.1]')):
            with self.subTest(selected=selected, required=required), self.assertRaises(ValueError):
                WORLD.require_minecraft_sdk(selected, required)

    def test_manifest_cannot_remove_source_or_root_absence_witnesses(self):
        inputs = {'provider.jar': 'a' * 64, 'root-policy.json': 'b' * 64}
        absent = ['root-override-a.json', 'root-override-b.json']
        GLM.require_input_coverage({'inputs': inputs, 'absent_root_overrides': absent}, set(inputs), absent)
        for actual_inputs, actual_absent in (({}, absent), ({'provider.jar': 'a' * 64}, absent), (inputs, []),
                                              (inputs, absent[:1]), (inputs | {'extra': 'c' * 64}, absent)):
            with self.assertRaises(ValueError):
                GLM.require_input_coverage({'inputs': actual_inputs, 'absent_root_overrides': actual_absent}, set(inputs), absent)


if __name__ == '__main__':
    unittest.main()
