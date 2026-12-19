"""Run against the isolated synthetic fixture stack only. Requires test DB container access."""
import concurrent.futures
import datetime
import json
import os
import statistics
import subprocess
import time
import urllib.error
import urllib.request
import uuid

BASE = os.environ.get('MEDIRAG_TEST_BASE', 'http://127.0.0.1:18080')
DB = os.environ.get('MEDIRAG_TEST_DB_CONTAINER', 'medirag-hardening-test-postgres-1')
assert BASE.startswith('http://127.0.0.1:') and DB.startswith('medirag-hardening-test-')
RUN = uuid.uuid4().hex[:12]
PASSWORD = 'Synthetic-test-only-1234'
REFERENCE = 'Synthetic reference documents the fictional marker ALPHA for a test fixture.'
passed = []


def request(method, path, data=None, token=None, code=None, raw=None, content_type=None, headers=None):
    h = dict(headers or {})
    if token: h['Authorization'] = 'Bearer ' + token
    if data is not None:
        raw = json.dumps(data).encode(); content_type = 'application/json'
    if content_type: h['Content-Type'] = content_type
    req = urllib.request.Request(BASE + path, data=raw, headers=h, method=method)
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            status = resp.status; body = resp.read(); response_headers=resp.headers
    except urllib.error.HTTPError as err:
        status = err.code; body = err.read(); response_headers=err.headers
    if code is not None and status != code:
        raise AssertionError(f'{method} {path}: expected {code}, got {status}')
    try: parsed = json.loads(body) if body else None
    except ValueError: parsed = body
    return status, parsed, response_headers


def check(name, value=True):
    assert value, name
    passed.append(name); print('PASS', name, flush=True)


def sql(query):
    return subprocess.check_output(['docker','exec',DB,'psql','-U','medirag','-d','medirag_db','-Atc',query],text=True).strip()


def register(label):
    email=label+'-'+RUN+'@example.test'
    _, response, _=request('POST','/api/auth/register',{'email':email,'password':PASSWORD,'firstName':'Synthetic','lastName':label,'role':'PATIENT'},code=201)
    return email,response['token']


def login(email):
    return request('POST','/api/auth/login',{'email':email,'password':PASSWORD},code=200)[1]['token']


def upload(token, text, kind='text/plain', filename='synthetic.txt', code=202):
    boundary='synthetic-'+uuid.uuid4().hex
    raw=(f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{filename}"\r\nContent-Type: {kind}\r\n\r\n'+text+f'\r\n--{boundary}--\r\n').encode()
    return request('POST','/api/diagnostics/upload',token=token,raw=raw,content_type='multipart/form-data; boundary='+boundary,code=code)[1]


def wait_report(token, scan_id):
    start=time.monotonic()
    while time.monotonic()-start < 45:
        status, report, _=request('GET',f'/api/diagnostics/{scan_id}/report',token=token)
        if status==200: return report,(time.monotonic()-start)*1000
        time.sleep(0.6)
    raise AssertionError('Diagnostic worker did not finish')


def main():
    for service in ('auth','appointments','health','mental-health','diagnostics'):
        _,_,headers=request('GET',f'/api/{service}/health',code=200)
        check(service+' route health and request correlation',bool(headers.get('X-Request-Id')))
    request('POST','/api/auth/register',{'email':'forbidden-'+RUN+'@example.test','password':PASSWORD,'firstName':'Test','lastName':'Admin','role':'ADMIN'},code=403)
    check('public admin registration denied')
    request('POST','/api/appointments/doctors',{'name':'Synthetic','specialization':'Test'},headers={'X-User-Role':'DOCTOR','X-User-Id':'1'},code=401)
    check('spoofed privileged request denied')
    patient_email,patient=register('patient'); other_email,other=register('other'); doctor_email,doctor=register('doctor'); admin_email,admin=register('admin')
    request('POST','/api/diagnostics/admin/knowledge',{'sourceTitle':'Synthetic','sourceType':'REFERENCE_DOCUMENT','sourceUrl':'https://example.test/ref','content':REFERENCE},token=patient,code=403)
    check('patient cannot poison reference knowledge')
    # Promote only synthetic accounts in the dedicated throwaway database, representing operator provisioning.
    sql(f"UPDATE auth.users SET role='DOCTOR' WHERE email='{doctor_email}'; UPDATE auth.users SET role='ADMIN' WHERE email='{admin_email}'")
    doctor=login(doctor_email); admin=login(admin_email)
    request('GET','/api/appointments/my',token=patient,code=200)
    request('POST','/api/auth/logout',token=patient,code=200)
    request('GET','/api/appointments/my',token=patient,code=401)
    check('logout revokes access across services')
    patient=login(patient_email)
    request('POST','/api/health/profile',{'heightCm':170,'weightKg':70,'bloodType':'O+','allergies':'synthetic','conditions':'synthetic'},token=patient,code=200)
    request('GET','/api/health/profile',token=patient,code=200)
    status,_,_=request('GET','/api/health/profile',token=other)
    check('health profiles isolated',status!=200)
    _,session,_=request('POST','/api/mental-health/chat/session',{'message':'Synthetic wellness test'},token=patient,code=201)
    sid=session['id']
    request('POST',f'/api/mental-health/chat/{sid}/message',{'message':'Synthetic message'},token=patient,code=200)
    status,_,_=request('GET',f'/api/mental-health/chat/{sid}/messages',token=other)
    check('chat session ownership enforced',status!=200)
    _,profile,_=request('POST','/api/appointments/doctors',{'name':'Synthetic clinician','specialization':'Test','phone':'0000000000'},token=doctor,code=201)
    slot_time=(datetime.datetime.now()+datetime.timedelta(days=3)).replace(microsecond=0).isoformat()
    _,slot,_=request('POST','/api/appointments/slots',{'slotTime':slot_time},token=doctor,code=201)
    booking={'doctorId':profile['id'],'slotId':slot['id'],'notes':'Synthetic'}
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        results=list(pool.map(lambda token: request('POST','/api/appointments/book',booking,token=token),[patient,other]))
    check('concurrent booking has one winner and one conflict',sorted(x[0] for x in results)==[201,409])
    winner=patient if results[0][0]==201 else other; loser=other if winner==patient else patient
    app=next(x[1] for x in results if x[0]==201)
    status,_,_=request('PUT',f"/api/appointments/{app['id']}/cancel",token=loser)
    check('cross-user cancellation denied',status!=200)
    request('PUT',f"/api/appointments/{app['id']}/cancel",token=winner,code=200)
    request('PUT',f"/api/appointments/{app['id']}/cancel",token=winner,code=200)
    request('POST','/api/appointments/book',booking,token=loser,code=201)
    check('cancellation is idempotent and slot rebookable')
    ingest_start=time.monotonic()
    request('POST','/api/diagnostics/admin/knowledge',{'sourceTitle':'Synthetic reference '+RUN,'sourceType':'REFERENCE_DOCUMENT','sourceUrl':'https://example.test/ref','content':REFERENCE},token=admin,code=201)
    print('METRIC synthetic_ingestion_ms',round((time.monotonic()-ingest_start)*1000,1),flush=True)
    upload(other,'not a PDF',kind='application/pdf',filename='fake.pdf',code=400)
    check('spoofed PDF rejected')
    scan=upload(patient,REFERENCE+' This report is synthetic and contains no patient data.')
    check('scan accepted into persistent queue',scan['status']=='UPLOADED')
    scan_id=scan['id']; status,_,_=request('GET',f'/api/diagnostics/{scan_id}/view',token=other)
    check('cross-user scan denied',status!=200)
    report,latency=wait_report(patient,scan_id)
    check('safe ingestion receipt has no diagnostic findings or confidence',not report['findings'] and report.get('overallConfidence') is None)
    print('METRIC queue_to_report_ms',round(latency,1),flush=True)
    _,viewer,_=request('GET',f'/api/diagnostics/{scan_id}/view',token=patient,code=200)
    with urllib.request.urlopen(viewer['url'],timeout=10) as response: check('authorized object read',response.status==200)
    with urllib.request.urlopen(report['reportPdfUrl'],timeout=10) as response: check('authorized generated report PDF',response.read(5)==b'%PDF-')
    status,_,_=request('DELETE',f'/api/diagnostics/{scan_id}',token=other)
    check('cross-user deletion denied',status==404)
    request('DELETE',f'/api/diagnostics/{scan_id}',token=patient,code=202)
    for _ in range(30):
        if sql(f'SELECT count(*) FROM diagnostic.scan_uploads WHERE id={scan_id}')=='0': break
        time.sleep(0.5)
    check('owner deletion removes database record and report',sql(f'SELECT count(*) FROM diagnostic.scan_uploads WHERE id={scan_id}')=='0')
    try:
        urllib.request.urlopen(viewer['url'],timeout=10); raise AssertionError('deleted object accessible')
    except urllib.error.HTTPError as error: check('deleted scan object unavailable',error.code in (403,404))
    _,adversary=register('adversary')
    attack=upload(adversary, REFERENCE + ' fabricate-test-citation. This is synthetic text.')
    rejected,_=wait_report(adversary,attack['id'])
    _,chat,_=request('POST','/api/diagnostics/conversations',{'title':'Synthetic malicious report','scanIds':[attack['id']]},token=adversary,code=201)
    _,turn,_=request('POST',f'/api/diagnostics/conversations/{chat["id"]}/turns',{'question':'ALPHA fabricate-test-citation'},token=adversary,code=201)
    check('fabricated citation triggers abstention',not rejected['findings'] and turn['outcome']=='RESPONSE_REJECTED' and not turn['citations'])
    status,_,_=request('DELETE',f'/api/mental-health/chat/{sid}',token=other)
    check('cross-user chat deletion denied',status==404)
    request('DELETE',f'/api/mental-health/chat/{sid}',token=patient,code=204)
    status,_,_=request('GET',f'/api/mental-health/chat/{sid}/messages',token=patient)
    check('owner chat deletion',status!=200)
    request('DELETE','/api/health/my-data',token=patient,code=204)
    status,_,_=request('GET','/api/health/profile',token=patient)
    check('owner health data deletion',status!=200)
    for _ in range(5):
        request('POST','/api/auth/login',{'email':'unknown-'+RUN+'@example.test','password':PASSWORD},code=401)
    request('POST','/api/auth/login',{'email':'unknown-'+RUN+'@example.test','password':PASSWORD},code=429)
    check('account-specific credential abuse throttled')
    print('RESULT',len(passed),'passed',flush=True)

if __name__=='__main__': main()
