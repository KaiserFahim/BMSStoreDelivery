"""Read-only known-LMX guard. No plugin bytecode is executed."""
from pathlib import Path
import argparse, hashlib, io, json, os, re, sys, zipfile

SKIP = {'.git', 'node_modules', '.venv'}
MAX_ENTRY = 128 * 1024 * 1024
MAX_EXPANDED = 1024 * 1024 * 1024

def archive(blob, label, findings, budget, depth=0):
    if depth > 8:
        raise ValueError('Nested archive depth exceeds inspection limit')
    with zipfile.ZipFile(io.BytesIO(blob)) as jar:
        # Some official API JARs repeat an identical central-directory record.
        # Read the ZipInfo with the complete boundary (same offset/data/CRC)
        # once; do not suppress
        # overlap errors for differing records or disable zipfile's safety checks.
        records = {}
        for info in jar.infolist():
            key = (info.header_offset, info.filename, info.CRC, info.file_size, info.compress_size, info.compress_type, info.flag_bits)
            previous = records.get(key)
            # zipfile assigns the full boundary to a different alias on 3.12
            # versus 3.14. Select it; keep overlap/CRC checking fully enabled.
            if previous is None or (info._end_offset or 0) > (previous._end_offset or 0):
                records[key] = info
        for info in records.values():
            if info.is_dir():
                continue
            if info.file_size > MAX_ENTRY:
                raise ValueError('Entry exceeds inspection limit: ' + info.filename)
            budget[0] += info.file_size
            if budget[0] > MAX_EXPANDED:
                raise ValueError('Expanded archive exceeds inspection limit')
            name = info.filename.replace('\\', '/')
            location = label + '!' + name
            if re.search(r'(^|/)l/M/x(/|$)', name) or name.rsplit('/', 1)[-1] == '.gitkeep_':
                findings.append(location + ': known LMX payload/marker entry')
            data = jar.read(info)  # Validates CRC while reading.
            if name.endswith('.class') and b'l/M/x/' in data:
                findings.append(location + ': LMX class reference')
            if name.lower().endswith('.jar'):
                archive(data, location, findings, budget, depth + 1)

def files(paths):
    result = set()
    for argument in paths:
        path = Path(argument)
        if not path.exists():
            raise FileNotFoundError(path)
        if path.is_dir():
            for parent, dirs, names in os.walk(path, followlinks=False):
                dirs[:] = [d for d in dirs if d not in SKIP and not (Path(parent)/d).is_symlink()]
                result.update((Path(parent)/n).resolve() for n in names if n.lower().endswith(('.jar', '.java')) and not (Path(parent)/n).is_symlink())
        elif not path.is_symlink():
            result.add(path.resolve())
    return sorted(result)

def scan(paths):
    findings, errors, jars, sources, hashes = [], [], 0, 0, {}
    for path in files(paths):
        try:
            blob = path.read_bytes()
            if path.suffix.lower() == '.jar':
                jars += 1
                hashes[str(path)] = hashlib.sha256(blob).hexdigest()
                archive(blob, str(path), findings, [0])
            elif path.suffix.lower() == '.java':
                sources += 1
                if b'l/M/x/' in blob or re.search(rb'\bl\s*\.\s*M\s*\.\s*x\s*\.', blob):
                    findings.append(str(path) + ': known LMX Java reference')
        except Exception as error:
            errors.append(str(path) + ': ' + str(error))
    if not jars and not sources:
        errors.append('No JARs or Java source files found')
    return {'scanner': 'Known LMX archive/class/source guard', 'jars': jars, 'java_sources': sources, 'findings': findings, 'errors': errors, 'sha256': hashes}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('paths', nargs='+')
    parser.add_argument('--json', type=Path)
    args = parser.parse_args()
    try:
        result = scan(args.paths)
    except Exception as error:
        result = {'findings': [], 'errors': [str(error)]}
    if args.json:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(result))
    return int(bool(result['findings'] or result['errors']))

if __name__ == '__main__':
    sys.exit(main())
