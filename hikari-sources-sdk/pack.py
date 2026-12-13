#!/usr/bin/env python3
"""Pack a Hikari source directory into a .hikari file."""
import argparse
import json
import re
import sys
import tempfile
import zipfile
from pathlib import Path
from urllib.parse import urlsplit

API_VERSION = 1
SCRIPT_API_VERSION = 2
MAX_ARCHIVE = 2 * 1024 * 1024
FILES = {'manifest.json': 16 * 1024, 'index.js': 1024 * 1024}
PLUGIN_ID = re.compile(r'[a-z][a-z0-9]*(?:[.-][a-z0-9]+)+')
LANGUAGE = re.compile(r'[a-z]{2,3}(?:-[a-z0-9]{2,8})*')
DNS_LABEL = re.compile(r'[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?')


def read_file(source, filename, limit):
    with (source / filename).open('rb') as stream:
        data = stream.read(limit + 1)
    if len(data) > limit:
        raise ValueError(f'{filename}: limit is {limit} bytes')
    try:
        return data, data.decode('utf-8')
    except UnicodeDecodeError as exc:
        raise ValueError(f'{filename}: expected UTF-8') from exc


def kotlin_length(text):
    return len(text.encode('utf-16-le', errors='surrogatepass')) // 2


def domain_ok(host):
    if not isinstance(host, str) or len(host) > 253:
        return False
    labels = host.split('.')
    return (len(labels) >= 2 and any('a' <= ch <= 'z' for ch in labels[-1])
            and all(DNS_LABEL.fullmatch(label) for label in labels))


def reject_constant(value):
    raise ValueError(f'invalid JSON constant: {value}')


def login_ok(value, domains):
    if not isinstance(value, str) or kotlin_length(value) > 2048:
        return False
    if any(ch.isspace() or ord(ch) < 32 or ch == '\\' for ch in value):
        return False
    try:
        url = urlsplit(value)
        return (url.scheme == 'https' and url.hostname in domains and url.port in (None, 443)
                and url.username is None and url.password is None)
    except ValueError:
        return False


def validate_manifest(text):
    try:
        manifest = json.loads(text, parse_constant=reject_constant)
    except (ValueError, RecursionError) as exc:
        raise ValueError(f'manifest.json: invalid JSON ({exc})') from exc
    if not isinstance(manifest, dict):
        raise ValueError('manifest.json: expected a JSON object')

    def require(valid, field, hint):
        if not valid:
            raise ValueError(f'manifest.json: {field}: {hint}')

    source_id = manifest.get('id')
    name = manifest.get('name')
    version = manifest.get('version')
    api_version = manifest.get('apiVersion')
    language = manifest.get('language')
    domains = manifest.get('domains', [])
    author = manifest.get('author')
    require(isinstance(source_id, str) and len(source_id) <= 96 and PLUGIN_ID.fullmatch(source_id),
            'id', 'use a stable dotted or dashed lowercase identifier, up to 96 characters')
    require(isinstance(name, str) and name.strip() and kotlin_length(name) <= 80
            and not any(ord(ch) < 32 or 127 <= ord(ch) <= 159 for ch in name),
            'name', 'use a non-blank string of up to 80 UTF-16 units without controls')
    require(type(version) is int and 1 <= version <= 2**31 - 1,
            'version', 'expected an integer from 1 to 2147483647')
    require(type(api_version) is int and api_version in (API_VERSION, SCRIPT_API_VERSION),
            'apiVersion', 'expected the integer 1 or 2')
    require(isinstance(language, str) and LANGUAGE.fullmatch(language),
            'language', 'expected a lowercase language tag such as en or pt-br')
    require(isinstance(domains, list) and len(domains) <= 32 and all(map(domain_ok, domains))
            and len(set(domains)) == len(domains),
            'domains', 'expected up to 32 unique exact lowercase DNS names without scheme or port')
    require(author is None or isinstance(author, str) and kotlin_length(author) <= 80,
            'author', 'expected null or a string of up to 80 UTF-16 units')
    require(manifest.get('iconUrl') is None or isinstance(manifest['iconUrl'], str),
            'iconUrl', 'expected null or a string')
    for flag in ('popular', 'latest', 'torrents'):
        require(type(manifest.get(flag, False)) is bool, flag, 'expected a boolean')
    settings = manifest.get('settings', [])
    validate_settings(settings, require)
    require(manifest.get('provider') is None, 'provider', 'built-in providers are not supported')
    login = manifest.get('loginUrl')
    require(api_version >= SCRIPT_API_VERSION or (not manifest.get('torrents') and login is None),
            'apiVersion', 'torrents and loginUrl require API 2')
    require(login is None or login_ok(login, domains), 'loginUrl',
            'expected an HTTPS URL on a declared domain')


def validate_settings(settings, require):
    def bounded_text(value, limit, allow_blank=False):
        return (isinstance(value, str) and kotlin_length(value) <= limit
                and (allow_blank or bool(value.strip()))
                and not any(ord(ch) < 32 or 127 <= ord(ch) <= 159 for ch in value))

    require(isinstance(settings, list) and len(settings) <= 24,
            'settings', 'expected a list of up to 24 settings')
    keys = set()
    for index, field in enumerate(settings):
        path = f'settings[{index}]'
        require(isinstance(field, dict), path, 'expected an object')
        key = field.get('key')
        require(isinstance(key, str) and re.fullmatch(r'[a-zA-Z][a-zA-Z0-9_]{0,47}', key)
                and key not in keys, path + '.key', 'expected a unique setting key')
        keys.add(key)
        require(bounded_text(field.get('label'), 80), path + '.label', 'expected a non-blank label')
        description = field.get('description')
        require(description is None or bounded_text(description, 240), path + '.description',
                'expected null or a non-blank description')
        kind = field.get('type')
        default = field.get('default')
        if kind == 'switch':
            require(type(default) is bool, path + '.default', 'expected a boolean')
        elif kind == 'select':
            options = field.get('options')
            require(isinstance(options, list) and 1 <= len(options) <= 24,
                    path + '.options', 'expected 1 to 24 choices')
            values = set()
            for option in options:
                require(isinstance(option, dict)
                        and bounded_text(option.get('label'), 80)
                        and bounded_text(option.get('value'), 80)
                        and option['value'] not in values,
                        path + '.options', 'expected labeled choices with unique values')
                values.add(option['value'])
            require(isinstance(default, str) and default in values,
                    path + '.default', 'expected one of the choice values')
        elif kind == 'text':
            limit = field.get('maxLength', 120)
            require(type(limit) is int and 1 <= limit <= 512, path + '.maxLength',
                    'expected an integer from 1 to 512')
            require(bounded_text(default, limit, allow_blank=True), path + '.default',
                    'expected a string within maxLength without control characters')
        else:
            require(False, path + '.type', 'expected switch, select, or text')


def pack(source, output):
    if output.suffix != '.hikari':
        raise ValueError('output filename must end with .hikari')
    manifest, manifest_text = read_file(source, 'manifest.json', FILES['manifest.json'])
    validate_manifest(manifest_text)
    script, script_text = read_file(source, 'index.js', FILES['index.js'])
    if not script_text.strip():
        raise ValueError('index.js: script must not be blank')
    entries = [('manifest.json', manifest), ('index.js', script)]

    output.parent.mkdir(parents=True, exist_ok=True)
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(dir=output.parent, prefix='.hikari-', delete=False) as stream:
            temporary = Path(stream.name)
            with zipfile.ZipFile(stream, 'w') as archive:
                for filename, data in entries:
                    entry = zipfile.ZipInfo(filename)  # fixed date, no host-dependent metadata
                    entry.create_system = 3
                    entry.external_attr = 0o100644 << 16
                    archive.writestr(entry, data)
        if temporary.stat().st_size > MAX_ARCHIVE:
            raise ValueError(f'archive exceeds {MAX_ARCHIVE} bytes')
        temporary.replace(output)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path, help='directory with manifest.json and index.js')
    parser.add_argument('output', type=Path, help='output .hikari filename')
    args = parser.parse_args()
    try:
        pack(args.source, args.output)
    except (OSError, ValueError) as exc:
        parser.exit(1, f'pack: {exc}\n')
    print(args.output)
    return 0


if __name__ == '__main__':
    sys.exit(main())