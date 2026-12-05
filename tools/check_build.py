"""Build and scan locally or in GitHub Actions. Requires JDK 21, Maven, Python 3, Node 22+."""
from pathlib import Path
import hashlib, json, os, shutil, subprocess, sys, urllib.request, xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent
os.chdir(ROOT)
TOOLS = ROOT/'tools'
REPORTS = ROOT/'scan-reports'
REPORTS.mkdir(exist_ok=True)

def run(command):
    subprocess.run([str(c) for c in command], check=True, cwd=ROOT)

def checks(paths, label):
    run([sys.executable, TOOLS/'lmx_guard.py', *paths, '--json', REPORTS/(label+'-deep.json')])
    run(['node', TOOLS/'aj_lmx_scan.mjs', *paths, '--json', REPORTS/(label+'-aj.json')])

def main():
    run([sys.executable, TOOLS/'test_lmx_guard.py'])
    dependencies = json.loads((TOOLS/'compile-apis.json').read_text())
    for dependency in dependencies:
        path = ROOT/'libs'/dependency['filename']
        if not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest() != dependency['sha256']:
            path.parent.mkdir(exist_ok=True)
            request = urllib.request.Request(dependency['url'], headers={'User-Agent':'BMS-clean-build'})
            with urllib.request.urlopen(request, timeout=120) as response:
                blob = response.read(64*1024*1024+1)
            if hashlib.sha256(blob).hexdigest() != dependency['sha256']:
                raise RuntimeError('Compile API checksum mismatch: '+dependency['filename'])
            path.write_bytes(blob)
    checks([ROOT], 'before-build')
    maven = [os.environ.get('MAVEN_CMD', 'mvn'), '--batch-mode', '--no-transfer-progress']
    if os.environ.get('MAVEN_REPO_LOCAL'):
        maven.append('-Dmaven.repo.local='+os.environ['MAVEN_REPO_LOCAL'])
    run(maven+['clean','verify'])
    # Recheck checked-in JARs, local API inputs, original/unshaded JARs and the final shaded JAR.
    checks([ROOT], 'after-build')
    ns = {'m':'http://maven.apache.org/POM/4.0.0'}
    pom = ET.parse(ROOT/'pom.xml').getroot()
    artifact = pom.findtext('m:artifactId', namespaces=ns)
    version = pom.findtext('m:version', namespaces=ns)
    name = artifact+'-'+version+'.jar'
    jar = ROOT/'target'/name
    if not jar.is_file(): raise RuntimeError('Expected build output missing: '+name)
    dist = ROOT/'dist'; dist.mkdir(exist_ok=True)
    shutil.copyfile(jar,dist/name)
    (dist/'SHA256SUMS').write_text(hashlib.sha256(jar.read_bytes()).hexdigest()+'  '+name+'\n')
    print('PASS: build, tests, aj-compatible raw scan and deep LMX scan. Verified output: dist/'+name)

if __name__ == '__main__':
    try: main()
    except Exception as error:
        print('BUILD BLOCKED: '+str(error),file=sys.stderr)
        sys.exit(1)
