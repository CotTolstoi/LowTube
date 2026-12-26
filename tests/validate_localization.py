"""Audit embedded catalogs and statically referenced UI translation keys. No network."""
import json
import re
from pathlib import Path
root = Path(__file__).resolve().parents[1]
source = (root / 'src/I18n.cs').read_text(encoding='utf-8-sig')
s = r'"(?:\\.|[^"\\])*"'
rows = re.findall(r'\{('+s+r'),new\[\]\{('+s+r'),('+s+r')\}\}', source)
catalog = {json.loads(k): (json.loads(uk), json.loads(ru)) for k, uk, ru in rows}
assert len(catalog) == len(rows) and len(catalog) >= 160
for key, translations in catalog.items():
    for value in translations:
        assert value.strip(), key
        assert sorted(re.findall(r'\{\d+(?:[^}]*)\}', key)) == sorted(re.findall(r'\{\d+(?:[^}]*)\}', value)), key
def pairs(name):
    """Literal pairs of a string-to-string table in I18n.cs."""
    body = re.search(name + r'=new Dictionary<string,string>\{([\s\S]*?)\n        \};', source).group(1)
    return {json.loads(a): json.loads(b) for a, b in re.findall(r'\{(' + s + r'),\s*(' + s + r')\}', body)}


compact, reworded = pairs('compactLabels'), pairs('reworded')
# Captions that reach L.T through a helper or a data table, not as its literal argument.
# Each rule captures the C# text whose literals are captions: (file or None for all, pattern).
rules = [
    (None, r'NavButton\((' + s + r'),'),
    (None, r'Add\(panel,(' + s + r'),'),
    (None, r'\b(?:CompactButton|FeatureWindow|AskText|FormatSelectionException)\((' + s + r')'),
    (None, r'\bSetCompactTip\(\w+,(' + s + r')\)'),
    (None, r'\bFeatureList\(new\[\]\{([^}]*)\}'),
    ('LibraryFeatures.cs', r'(?<![\w.])item\((' + s + r'),'),
    ('MainForm.cs', r'(?<![\w.])add\((' + s + r'),'),
    ('VideoSettingsForm.cs', r'=flag\((' + s + ',' + s + r'),'),
    ('VideoSettingsForm.cs', r'\bLabel=(' + s + r')'),
    ('BufferEditor.cs', r'\bAdd\(grid,\d+,(' + s + r')'),
    ('ContentFeeds.cs', r'\bLabels=\{([^}]*)\}'),
    ('Equalizer.cs', r'\bNames=\{([^}]*)\}'),
    ('FeedCache.cs', r'\bNames=\{([^}]*)\}'),
    ('ResourceProfiles.cs', r'string LabelKey\([^)]*\) \{([\s\S]*?)\n        \}'),
    ('WorkspaceFeatures.cs', r'\{(' + s + r'),"[a-z/-]+"\}'),
    # Stored download states are shown through L.T(j.State).
    ('DownloadManager.cs', r'\bState=(?!=)([^;,}]*)'),
]
matched = [0] * len(rules)
used = set()
unaudited = {}
for path in (root / 'src').glob('*.cs'):
    if path.name == 'I18n.cs':
        continue
    text = path.read_text(encoding='utf-8-sig')
    for start in re.finditer(r'(?:L\.T|Ui\.Label|Ui\.Button)\(', text):
        # Parse the first argument, including conditional expressions.
        i = start.end()
        depth = 0
        while i < len(text):
            if text[i] == '"':
                literal = re.match(s, text[i:])
                assert literal, (path, i)
                # A ternary condition can compare a stable container ID, e.g. Kind == "MP3".
                if not text[start.end():i].rstrip().endswith(('==', '!=')):
                    used.add(json.loads(literal.group()))
                i += literal.end()
                continue
            c = text[i]
            if c == '(':
                depth += 1
            elif c == ')':
                if depth == 0:
                    break
                depth -= 1
            elif c == ',' and depth == 0:
                break
            i += 1
    for number, (name, pattern) in enumerate(rules):
        if name in (None, path.name):
            for part in re.findall(pattern, text):
                found = [json.loads(key) for key in re.findall(s, part)]
                matched[number] += len(found)
                used.update(found)
    # Ukrainian/Russian user captions must live in the catalog, except language names.
    tokens = re.findall(r'//[^\n]*|/\*[\s\S]*?\*/|\'(?:\\.|[^\'\\])+\'|@"(?:""|[^"])*"|'+s, text)
    for literal in tokens:
        if not literal.startswith('"'):
            continue
        value = json.loads(literal)
        if value in catalog:
            unaudited.setdefault(value, path.name)
        if re.search('[А-Яа-яІіЇїЄєҐґ]', value):
            assert value in ('Українська', 'Русский') or (path.name == 'LocalFeeds.cs' and value in ('українською', 'на русском')), (path, value)
used.discard('')
used.update(compact)
used.update(label for label in compact.values() if re.search('[A-Za-z]', label))
assert reworded.keys().isdisjoint(catalog) and reworded.keys() <= used, 'Remove unused rewordings'
used = {reworded.get(key, key) for key in used}
assert used <= catalog.keys(), sorted(used - catalog.keys())
# Keep the rules above in step with the code: a renamed helper or a new one must not escape the audit.
assert all(matched), ('Rules without a match', [rule for rule, count in zip(rules, matched) if not count])
unaudited = {key: name for key, name in unaudited.items() if key not in used}
assert not unaudited, ('Catalog keys used in a way the audit does not follow; add a rule', unaudited)
print('PASS:', len(catalog), 'complete EN/UK/RU entries with matching placeholders')
print('PASS:', len(used), 'referenced translation keys found; no hardcoded Cyrillic captions')
