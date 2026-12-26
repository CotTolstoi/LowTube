"""Offline export fixture: Python + yt-dlp. No real browser profile is used."""
import base64,ctypes,json,os,sqlite3,subprocess,sys,tempfile
from pathlib import Path
class Blob(ctypes.Structure):_fields_=[('size',ctypes.c_uint32),('data',ctypes.POINTER(ctypes.c_char))]
def protect(raw):
 source=ctypes.create_string_buffer(raw,len(raw));out=Blob()
 assert ctypes.windll.crypt32.CryptProtectData(ctypes.byref(Blob(len(raw),source)),None,None,None,None,1,ctypes.byref(out))
 try:return ctypes.string_at(out.data,out.size)
 finally:ctypes.windll.kernel32.LocalFree(ctypes.cast(out.data,ctypes.c_void_p))
def export(browser,fixture,target):
 return subprocess.run([sys.executable,'-m','yt_dlp','--ignore-config','--no-plugin-dirs','--no-js-runtimes','--cookies-from-browser',browser,'--cookies',str(target),'--load-info-json',str(fixture),'--skip-download','--quiet','--no-warnings'],capture_output=True,text=True,env={**os.environ,'HTTP_PROXY':'http://127.0.0.1:1','HTTPS_PROXY':'http://127.0.0.1:1'},timeout=30)
with tempfile.TemporaryDirectory() as directory:
 p=Path(directory);db=sqlite3.connect(p/'cookies.sqlite')
 db.execute('CREATE TABLE moz_cookies (host TEXT,name TEXT,value TEXT,path TEXT,expiry INTEGER,isSecure INTEGER,isHttpOnly INTEGER,originAttributes TEXT)')
 db.execute('INSERT INTO moz_cookies VALUES (?,?,?,?,?,?,?,?)',('.youtube.com','TEST_SESSION','FAKE_VALUE','/',2000000000,1,1,''));db.commit();db.close()
 fixture=p/'fixture.json';fixture.write_text(json.dumps(dict(id='session-export',title='session-export',extractor='generic',webpage_url='https://www.youtube.com/',url='https://www.youtube.com/',ext='mp4')))
 result=export('firefox:'+str(p),fixture,p/'export.txt')
 assert result.returncode==0,result.stderr
 assert 'FAKE_VALUE' in (p/'export.txt').read_text()
 print('PASS: synthetic Firefox cookie export with an unreachable network proxy')
 # The multi-profile Opera layout: Local State beside Default, cookies inside it.
 if os.name=='nt':
  root=p/'Opera Stable';profile=root/'Default';(profile/'Network').mkdir(parents=True)
  (root/'Local State').write_text(json.dumps(dict(os_crypt=dict(encrypted_key=base64.b64encode(b'DPAPI'+protect(bytes(32))).decode()))),encoding='utf-8')
  db=sqlite3.connect(profile/'Network'/'Cookies')
  db.execute('CREATE TABLE meta (key TEXT,value TEXT)');db.execute("INSERT INTO meta VALUES ('version','24')")
  db.execute('CREATE TABLE cookies (host_key TEXT,name TEXT,value TEXT,encrypted_value BLOB,path TEXT,expires_utc INTEGER,is_secure INTEGER)')
  db.execute('INSERT INTO cookies VALUES (?,?,?,?,?,?,?)',('.youtube.com','TEST_SESSION','FAKE_CHROMIUM',b'','/',13644473600000000,1));db.commit();db.close()
  result=export('chromium:'+str(profile),fixture,p/'chromium.txt')
  assert result.returncode==0,result.stderr
  row=next(line for line in (p/'chromium.txt').read_text().splitlines() if 'FAKE_CHROMIUM' in line).split('\t')
  # SavedSession.Filter accepts either unit; SessionCookieRegressionTests covers the conversion.
  assert row[4] in ('13644473600000000','2000000000'),row[4]
  print('PASS: synthetic Chromium-family cookie export, expiry '+row[4])
  assert export('opera:'+str(profile),fixture,p/'opera.txt').returncode!=0,'yt-dlp now accepts opera child profiles; BrowserSessions.Argument may drop its chromium mapping'
  print('PASS: Opera child profile needs the chromium engine')
