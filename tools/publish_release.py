"""Publish only previously scanned build artifacts on version tags."""
import hashlib, json, os, urllib.request, urllib.error
from pathlib import Path
from urllib.parse import urlencode

token=os.environ['GH_TOKEN'];repo=os.environ['GITHUB_REPOSITORY'];tag=os.environ['GITHUB_REF_NAME']
assert tag.startswith('v') and os.environ['GITHUB_REF_TYPE']=='tag'
base='https://api.github.com/repos/'+repo
def request(method,url,data=None,content_type='application/json'):
    if isinstance(data,dict):data=json.dumps(data).encode()
    req=urllib.request.Request(url,data=data,method=method,headers={'Authorization':'Bearer '+token,'Accept':'application/vnd.github+json','X-GitHub-Api-Version':'2022-11-28','Content-Type':content_type})
    with urllib.request.urlopen(req,timeout=120) as response:
        blob=response.read()
        return json.loads(blob) if blob else None
try:release=request('GET',base+'/releases/tags/'+tag)
except urllib.error.HTTPError as e:
    if e.code!=404:raise
    release=request('POST',base+'/releases',{'tag_name':tag,'name':tag,'target_commitish':os.environ['GITHUB_SHA'],'body':'Built and tested by GitHub Actions. aj-compatible raw LMX check and deep archive/class/source guard passed. SHA256SUMS is included. These checks target known LMX indicators.'})
paths=sorted(Path('dist').glob('*.jar'))
assert len(paths)==1,'Exactly one final plugin JAR is required'
jar=paths[0];expected=hashlib.sha256(jar.read_bytes()).hexdigest()+'  '+jar.name
assert Path('dist/SHA256SUMS').read_text().strip()==expected
for path in [jar,Path('dist/SHA256SUMS')]:
    for asset in release['assets']:
        if asset['name']==path.name:request('DELETE',base+'/releases/assets/'+str(asset['id']))
    request('POST',release['upload_url'].split('{')[0]+'?'+urlencode({'name':path.name}),path.read_bytes(),'application/octet-stream')
print('Published scanned release: '+release['html_url'])
