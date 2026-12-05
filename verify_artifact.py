from pathlib import Path
import sys,zipfile,io,hashlib
def verify(blob):
 with zipfile.ZipFile(io.BytesIO(blob)) as jar:
  assert jar.testzip() is None, "Corrupt archive"
  for name in jar.namelist():
   assert not name.startswith("l/M/x/") and name != ".gitkeep_", "LMX payload: " + name
   if name.endswith(".class"): assert b"l/M/x/" not in jar.read(name), "LMX reference: " + name
   if name.endswith(".jar"): verify(jar.read(name))
for argument in sys.argv[1:]:
 path=Path(argument);blob=path.read_bytes();verify(blob)
 print(hashlib.sha256(blob).hexdigest()+"  "+path.name+" (known LMX checks passed)")
if len(sys.argv)<2: raise SystemExit("Usage: python verify_artifact.py target/Plugin.jar")
