import io, struct, subprocess, sys, tempfile, unittest, zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
def jar(path, entries):
    with zipfile.ZipFile(path, 'w', compression=zipfile.ZIP_DEFLATED) as z:
        for name, data in entries.items(): z.writestr(name, data)

class GuardTests(unittest.TestCase):
    def run_guard(self, tool, path):
        prefix = ['node', str(HERE/'aj_lmx_scan.mjs')] if tool == 'aj' else [sys.executable, str(HERE/'lmx_guard.py')]
        return subprocess.run(prefix+[str(path)], capture_output=True, text=True).returncode
    def test_clean_jar_passes_both(self):
        with tempfile.TemporaryDirectory() as t:
            p=Path(t)/'clean.jar'; jar(p, {'plugin.yml':'name: Clean', 'example/Main.class':b'ordinary bytes'})
            for tool in ['aj', 'deep']: self.assertEqual(0, self.run_guard(tool,p))
    def test_payload_rejected_by_both(self):
        with tempfile.TemporaryDirectory() as t:
            p=Path(t)/'flagged.jar'; jar(p, {'l/M/x/Control.class':b'nonexecutable synthetic fixture'})
            for tool in ['aj', 'deep']: self.assertNotEqual(0, self.run_guard(tool,p))
    def test_nested_payload_rejected(self):
        with tempfile.TemporaryDirectory() as t:
            inner=io.BytesIO(); jar(inner, {'l/M/x/Control.class':b'nonexecutable fixture'})
            p=Path(t)/'nested.jar';jar(p, {'libs/inner.jar':inner.getvalue()})
            self.assertNotEqual(0,self.run_guard('deep',p))
    def test_injected_source_rejected(self):
        with tempfile.TemporaryDirectory() as t:
            p=Path(t)/'Example.java';p.write_text('import l.M.x.Payload;')
            self.assertNotEqual(0,self.run_guard('deep',p))
    def test_class_reference_without_payload_rejected(self):
        with tempfile.TemporaryDirectory() as t:
            p=Path(t)/'reference.jar';jar(p, {'Main.class':b'constant-pool-l/M/x/Payload'})
            self.assertNotEqual(0,self.run_guard('deep',p))
    def test_corrupt_jar_fails_closed(self):
        with tempfile.TemporaryDirectory() as t:
            p=Path(t)/'broken.jar';p.write_bytes(b'broken')
            self.assertNotEqual(0,self.run_guard('deep',p))
    def test_identical_central_directory_alias_is_read_once(self):
        with tempfile.TemporaryDirectory() as t:
            p=Path(t)/'duplicate.jar';jar(p, {'Main.class':b'ordinary bytes'})
            data=p.read_bytes();end=data.rfind(b'PK\x05\x06');record=bytearray(data[end:])
            size,offset=struct.unpack_from('<II',record,12)
            central=data[offset:offset+size]
            struct.pack_into('<HHI',record,8,2,2,size*2)
            p.write_bytes(data[:offset]+central+central+record)
            self.assertEqual(0,self.run_guard('deep',p))
    def test_empty_or_missing_input_fails_closed(self):
        with tempfile.TemporaryDirectory() as t:
            for tool in ['aj','deep']:
                self.assertNotEqual(0,self.run_guard(tool,Path(t)))
                self.assertNotEqual(0,self.run_guard(tool,Path(t)/'missing.jar'))

if __name__ == '__main__': unittest.main()
