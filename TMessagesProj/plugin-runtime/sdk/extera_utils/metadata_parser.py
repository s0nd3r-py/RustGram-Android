# This is the source code of the exteraGram plugins SDK.
#
# We do not and cannot prevent the use of our code,
# but be respectful and credit the original author.
#
# Copyright @exteraGram, 2022-2026
#
# Licensed under the GNU GPL v. 3 or later, with the additional terms
# in ADDITIONAL_TERMS.md at the root of the repository.

# RustGram adaptation for isolated processes. See plugin-runtime/licenses/EXTERAGRAM_TERMS.md.
import ast
import io
import tokenize

MAX_SOURCE_BYTES = 2 * 1024 * 1024
MAX_STATEMENT_CHARS = 64 * 1024

ALLOWED_KEYS = {
    "__id__", "__name__",
    "__description__", "__author__",
    "__version__", "__icon__",
    "__min_version__", "__requirements__",
    "__app_version__", "__sdk_version__",
    "__category__"
}


def _metadata_statements(source):
    lines = source.splitlines(keepends=True)
    indent = 0
    start = None
    line_start = True
    for token in tokenize.generate_tokens(io.StringIO(source).readline):
        if token.type == tokenize.INDENT:
            indent += 1
            continue
        if token.type == tokenize.DEDENT:
            indent -= 1
            continue
        if token.type in (tokenize.NEWLINE, tokenize.ENDMARKER):
            if start is not None:
                (start_row, start_col), (end_row, end_col) = start, token.end
                if end_row == start_row:
                    text = lines[start_row - 1][start_col:end_col]
                else:
                    text = lines[start_row - 1][start_col:] + "".join(lines[start_row:end_row - 1]) + lines[end_row - 1][:end_col]
                if len(text) <= MAX_STATEMENT_CHARS:
                    yield text
                start = None
            line_start = True
            continue
        elif token.type in (tokenize.NL, tokenize.COMMENT):
            continue
        elif line_start and indent == 0 and token.type == tokenize.NAME and token.string in ALLOWED_KEYS:
            start = token.start
        line_start = False


def get_metadata(source):
    """Read a UTF-8 source buffer. Never run plugin code during installation."""
    import re
    if len(source) > MAX_SOURCE_BYTES:
        raise ValueError('size')
    tree = ast.parse(source, filename='<plugin>')
    compile(tree, '<plugin>', 'exec', dont_inherit=True)
    metadata = {}
    for statement in _metadata_statements(source):
        for node in ast.parse(statement).body:
            if not isinstance(node, ast.Assign):
                continue
            for target in node.targets:
                if isinstance(target, ast.Name) and target.id in ALLOWED_KEYS:
                    key = target.id[2:-2]
                    if key in metadata:
                        raise ValueError('duplicate metadata')
                    if isinstance(node.value, ast.Constant) and type(node.value.value) in (str, int, float):
                        metadata[key] = str(node.value.value)
                    elif isinstance(node.value, ast.List) and key == 'requirements':
                        metadata[key] = ','.join(str(elt.value) for elt in node.value.elts if isinstance(elt, ast.Constant))
                    else:
                        raise ValueError('nonliteral metadata')
    if not re.fullmatch(r'[a-zA-Z][a-zA-Z0-9_-]{1,31}', metadata.get('id', '')):
        raise ValueError('id')
    if not metadata.get('name', '').strip() or not any(isinstance(n, ast.ClassDef) for n in tree.body):
        raise ValueError('missing name or class')
    for key, value in metadata.items():
        if len(value) > (2048 if key == 'description' else 180) or any(c in value for c in '\x00\u202a\u202b\u202d\u202e\u2066\u2067\u2068\u2069'):
            raise ValueError('invalid label')
    if 'min_version' in metadata:
        metadata.setdefault('app_version', '>=' + metadata['min_version'])
    # Capability hints for the confirmation sheet. The UID boundary is enforced independently by Android.
    modules = set()
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            modules.update(a.name.split('.')[0] for a in node.names)
        elif isinstance(node, ast.ImportFrom) and node.module:
            modules.add(node.module.split('.')[0])
    unavailable = modules.intersection({'java', 'android', 'org', 'com', 'dalvik', 'hook_utils',
                                        'ctypes', 'socket', 'requests', 'subprocess', 'multiprocessing', 'jnius'})
    metadata['unsupported'] = sorted(unavailable)
    return metadata
