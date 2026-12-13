import json
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

SDK = Path(__file__).resolve().parents[1]
MANIFEST = {
    'id': 'example.test', 'name': 'Test', 'version': 1,
    'apiVersion': 1, 'language': 'en', 'domains': ['example.com'],
}


class PackTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(dir=SDK)
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.source = self.root / 'source'
        self.source.mkdir()
        self.output = self.root / 'test.hikari'
        self.manifest = self.source / 'manifest.json'
        self.set_manifest()
        self.script = self.source / 'index.js'
        self.script.write_bytes(b'/* source */\n')

    def set_manifest(self, **fields):
        self.manifest.write_text(json.dumps({**MANIFEST, **fields}), encoding='utf-8')

    def pack(self, output=None):
        return subprocess.run(
            [sys.executable, str(SDK / 'pack.py'), str(self.source),
             str(self.output if output is None else output)],
            capture_output=True, text=True, encoding='utf-8', errors='replace',
        )

    def assert_rejected(self, field):
        result = self.pack()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(field, result.stderr)
        self.assertFalse(self.output.exists())

    def test_creates_repeatable_zip_with_only_two_root_files(self):
        (self.source / 'ignored.txt').write_bytes(b'not part of package')
        result = self.pack()
        self.assertEqual(result.returncode, 0, result.stderr)
        with zipfile.ZipFile(self.output) as archive:
            self.assertEqual(archive.namelist(), ['manifest.json', 'index.js'])
            self.assertIsNone(archive.testzip())
            for entry in archive.namelist():
                self.assertEqual(archive.read(entry), (self.source / entry).read_bytes())
        other = self.root / 'repeat.hikari'
        result = self.pack(other)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.output.read_bytes(), other.read_bytes())

    def test_packs_settings_schema(self):
        self.set_manifest(settings=[
            {'key': 'finishedOnly', 'type': 'switch', 'label': 'Finished only', 'default': False},
            {'key': 'mirror', 'type': 'select', 'label': 'Mirror', 'default': 'main',
             'options': [{'value': 'main', 'label': 'Main'}, {'value': 'spare', 'label': 'Spare'}]},
            {'key': 'prefix', 'type': 'text', 'label': 'Prefix', 'default': '', 'maxLength': 16},
        ])
        result = self.pack()
        self.assertEqual(result.returncode, 0, result.stderr)
        with zipfile.ZipFile(self.output) as archive:
            self.assertEqual(archive.read('manifest.json'), self.manifest.read_bytes())

    def test_rejects_invalid_setting_defaults(self):
        for field in (
            {'key': 'toggle', 'type': 'switch', 'label': 'Toggle', 'default': 'false'},
            {'key': 'mirror', 'type': 'select', 'label': 'Mirror', 'default': 'missing',
             'options': [{'value': 'main', 'label': 'Main'}]},
            {'key': 'prefix', 'type': 'text', 'label': 'Prefix', 'default': 'too long', 'maxLength': 4},
        ):
            with self.subTest(field=field):
                self.set_manifest(settings=[field])
                self.assert_rejected('settings')

    def test_rejects_duplicate_setting_keys(self):
        field = {'key': 'toggle', 'type': 'switch', 'label': 'Toggle', 'default': True}
        self.set_manifest(settings=[field, field])
        self.assert_rejected('settings')

    def test_rejects_unsupported_api(self):
        self.set_manifest(apiVersion=3)
        self.assert_rejected('apiVersion')

    def test_packs_torrents_with_external_script(self):
        self.set_manifest(apiVersion=2, torrents=True, loginUrl='https://example.com/login')
        result = self.pack()
        self.assertEqual(result.returncode, 0, result.stderr)
        with zipfile.ZipFile(self.output) as archive:
            self.assertEqual(archive.namelist(), ['manifest.json', 'index.js'])
            self.assertEqual(archive.read('index.js'), self.script.read_bytes())

    def test_rejects_manifest_only_packages(self):
        self.set_manifest(apiVersion=2, torrents=True)
        self.script.unlink()
        self.assert_rejected('index.js')

    def test_script_cannot_claim_native_provider(self):
        self.set_manifest(apiVersion=2, provider='legacy-provider')
        self.assert_rejected('provider')

    def test_rejects_login_outside_declared_domains(self):
        self.set_manifest(apiVersion=2, loginUrl='https://other.example/login')
        self.assert_rejected('loginUrl')

    def test_rejects_boolean_or_out_of_range_version(self):
        for version in (True, 0, 2**31):
            with self.subTest(version=version):
                self.set_manifest(version=version)
                self.assert_rejected('version')

    def test_rejects_wrong_wire_field_language(self):
        manifest = {**MANIFEST, 'lang': 'en'}
        del manifest['language']
        self.manifest.write_text(json.dumps(manifest), encoding='utf-8')
        self.assert_rejected('language')

    def test_rejects_non_exact_or_duplicate_domains(self):
        for domains in (['*.example.com'], ['https://example.com'], ['example.com:443'],
                        ['127.0.0.1'], ['EXAMPLE.COM'], ['example.com', 'example.com']):
            with self.subTest(domains=domains):
                self.set_manifest(domains=domains)
                self.assert_rejected('domains')

    def test_rejects_invalid_utf8_and_blank_script(self):
        for payload in (b'\xff', b' \r\n\t'):
            with self.subTest(payload=payload):
                self.script.write_bytes(payload)
                self.assert_rejected('index.js')

    def test_enforces_uncompressed_byte_limits(self):
        self.script.write_bytes(b'x' * (1024 * 1024 + 1))
        self.assert_rejected('index.js')
        self.script.write_bytes(b'/* source */\n')
        self.manifest.write_bytes(self.manifest.read_bytes().ljust(16 * 1024 + 1, b' '))
        self.assert_rejected('manifest.json')

    def test_rejects_wrong_extension(self):
        result = self.pack(self.root / 'test.zip')
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('.hikari', result.stderr)
        self.assertFalse((self.root / 'test.zip').exists())


if __name__ == '__main__':
    unittest.main()