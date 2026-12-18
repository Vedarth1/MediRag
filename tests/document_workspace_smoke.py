"""Synthetic report-workspace integration test. Run only against an isolated local test stack."""
import concurrent.futures
import json
import os
import time
import urllib.error
import urllib.request
import uuid

import smoke_test as smoke

DIRECT = os.environ.get('MEDIRAG_TEST_DIAGNOSTIC', 'http://127.0.0.1:28085')
assert DIRECT.startswith('http://127.0.0.1:')
GATEWAY = smoke.BASE
REF = smoke.REFERENCE

def api(method, path, token=None, data=None, code=None, raw=None, content_type=None, direct=False):
    base = DIRECT if direct else GATEWAY
    headers = {'Authorization': 'Bearer ' + token} if token else {}
    if data is not None:
        content_type = 'application/json'; raw = json.dumps(data).encode()
    if content_type: headers['Content-Type'] = content_type
    req = urllib.request.Request(base + path, data=raw, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=35) as response:
            status, body = response.status, response.read()
    except urllib.error.HTTPError as error:
        status, body = error.code, error.read()
    if code is not None and status != code: raise AssertionError(f'{method} {path}: expected {code}, got {status}')
    return status, json.loads(body) if body else None

def upload(token, data, filename, mime='text/plain', direct=True):
    boundary = 'workspace-' + uuid.uuid4().hex
    if isinstance(data, str): data = data.encode()
    body = (f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{filename}"\r\nContent-Type: {mime}\r\n\r\n').encode()+data+f'\r\n--{boundary}--\r\n'.encode()
    return api('POST','/api/diagnostics/upload', token, code=202, raw=body,
               content_type='multipart/form-data; boundary='+boundary, direct=direct)[1]

def wait_status(token, scan, expected):
    for _ in range(60):
        _, item=api('GET',f'/api/diagnostics/{scan}/status',token,code=200,direct=True)
        if item['status']==expected: return item
        if item['status'] in ('FAILED','COMPLETED') and item['status']!=expected:
            raise AssertionError(f'Unexpected document state {item["status"]}: {item.get("failureCode")}')
        time.sleep(.7)
    raise AssertionError(f'Timed out waiting for {expected}')

def pdf_bytes():
    # A minimal two-page PDF containing only deterministic synthetic text.
    page_text = ['Synthetic page one contains the fictional ALPHA reference and test marker.',
                 'Synthetic page two contains the fictional BETA marker and value 456.']
    stream = [f'BT /F1 12 Tf 50 740 Td ({text}) Tj ET'.encode() for text in page_text]
    objects = [b'<< /Type /Catalog /Pages 2 0 R >>', b'<< /Type /Pages /Count 2 /Kids [3 0 R 4 0 R] >>',
               b'<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 6 0 R >>',
               b'<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 7 0 R >>',
               b'<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>']
    objects += [f'<< /Length {len(s)} >>\nstream\n'.encode()+s+b'\nendstream' for s in stream]
    data=bytearray(b'%PDF-1.4\n'); offsets=[]
    for i, obj in enumerate(objects,1):
        offsets.append(len(data)); data.extend(f'{i} 0 obj\n'.encode()+obj+b'\nendobj\n')
    xref=len(data); data.extend(f'xref\n0 {len(objects)+1}\n0000000000 65535 f \n'.encode())
    for offset in offsets: data.extend(f'{offset:010d} 00000 n \n'.encode())
    data.extend(f'trailer\n<< /Size {len(objects)+1} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n'.encode())
    return bytes(data)

def main():
    check=smoke.check
    owner_email, owner=smoke.register('workspace-owner'); _, other=smoke.register('workspace-other'); admin_email,_=smoke.register('workspace-admin')
    smoke.sql(f"UPDATE auth.users SET role='ADMIN' WHERE email='{admin_email}'")
    admin=smoke.login(admin_email)
    smoke.request('POST','/api/diagnostics/admin/knowledge',{'sourceTitle':'Synthetic workspace '+smoke.RUN,'sourceType':'REFERENCE_DOCUMENT','sourceUrl':'https://example.test/workspace','content':REF},token=admin,code=201)
    check('administrator reference seeded')
    text=REF+' This is a synthetic patient report for workspace '+smoke.RUN+'.'
    first=upload(owner,text,'first.txt',direct=False)
    check('queued upload returns status and attempt metadata',first['status']=='UPLOADED' and first['analysisAttempts']==0 and not first['duplicate'])
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        duplicates=list(pool.map(lambda n: upload(owner,text,f'duplicate-{n}.txt'),[1,2]))
    check('concurrent repeated uploads return original document',all(x['id']==first['id'] and x['duplicate'] for x in duplicates))
    check('only one persisted document for duplicate bytes',smoke.sql(f'SELECT count(*) FROM diagnostic.scan_uploads WHERE id={first["id"]}')=='1')
    separate=upload(other,text,'own.txt',direct=False)
    check('same bytes uploaded by another user remain isolated',separate['id']!=first['id'] and not separate['duplicate'])
    race_text = REF + ' unique concurrent upload ' + smoke.RUN
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        race=list(pool.map(lambda n: upload(other,race_text,f'race-{n}.txt'),[1,2]))
    check('concurrent first-time upload stores exactly one logical document',race[0]['id']==race[1]['id'] and sorted(item['duplicate'] for item in race)==[False,True])
    wait_status(owner,first['id'],'COMPLETED'); wait_status(other,separate['id'],'COMPLETED')
    api('GET',f'/api/diagnostics/{first["id"]}/status',other,code=404)
    check('foreign document status denied')
    second=upload(owner,pdf_bytes(),'pages.pdf','application/pdf',direct=False)
    wait_status(owner,second['id'],'COMPLETED')
    _,items=api('GET','/api/diagnostics/documents?status=COMPLETED&page=0&size=1',owner,code=200)
    check('document library paginates status-filtered owner records',len(items['items'])==1 and items['totalElements']==2 and items['hasNext'])
    api('POST','/api/diagnostics/conversations',other,{'title':'Foreign','scanIds':[first['id']]},code=404)
    check('foreign document cannot be selected in conversation')
    api('POST','/api/diagnostics/conversations',owner,{'title':'Duplicate sources','scanIds':[first['id'],first['id']]},code=400)
    check('duplicate source selection rejected')
    _,chat=api('POST','/api/diagnostics/conversations',owner,{'title':'Report review','scanIds':[first['id'],second['id']]},code=201)
    cid=chat['id']; path=f'/api/diagnostics/conversations/{cid}'
    _,renamed=api('PUT',path,owner,{'title':'Synthetic selected review'},code=200)
    _,listed=api('GET','/api/diagnostics/conversations?search=SELECTED&page=0&size=1',owner,code=200)
    check('persistent conversation rename and search',renamed['title']=='Synthetic selected review' and listed['items'][0]['id']==cid)
    api('GET',path,other,code=404); api('GET',path+'/turns',other,code=404); api('POST',path+'/turns',other,{'question':'BETA?'},code=404)
    check('conversation and transcript access are owner scoped')
    started=time.monotonic()
    _,turn=api('POST',path+'/turns',owner,{'question':'What does the fictional BETA marker and value 456 mean in this report?'},code=201)
    print('METRIC document_question_ms',round((time.monotonic()-started)*1000,1),flush=True)
    check('document-specific answer carries real page and source link',turn['outcome']=='ANSWERED' and any(c['scanId']==second['id'] and c['pageNumber']==2 and '456' in c['excerpt'] for c in turn['citations']))
    _,follow=api('POST',path+'/turns',owner,{'question':'What else is mentioned about it?'},code=201)
    check('multi-turn context resolves follow-up',follow['outcome']=='ANSWERED' and 'BETA' in follow['answer'])
    _,stored=api('GET',path+'/turns?page=0&size=1',owner,code=200)
    check('transcript persists with bounded pagination',stored['totalElements']==2 and stored['items'][0]['id']==turn['id'] and stored['hasNext'])
    _,invalid=api('POST',path+'/turns',owner,{'question':'BETA fabricate-test-citation'},code=201,direct=True)
    check('fabricated citation rejected and not exposed',invalid['outcome']=='RESPONSE_REJECTED' and not invalid['citations'])
    # A deterministic provider outage is injected for a new report; only an explicit owner retry can requeue it.
    failed=upload(owner,REF+' TRANSIENT_FIXTURE_'+smoke.RUN+' Synthetic staged failure for regression.','recover.txt',direct=False)
    state=wait_status(owner,failed['id'],'FAILED')
    check('provider outage recorded as retryable failure',state['analysisAttempts']==1 and state['retryable'] and state['failureCode']=='PROCESSING_FAILED')
    api('POST',f'/api/diagnostics/{failed["id"]}/retry',other,code=404,direct=True)
    api('POST',f'/api/diagnostics/{failed["id"]}/retry',owner,code=202)
    recovered=wait_status(owner,failed['id'],'COMPLETED')
    check('owner retry succeeds with incremented attempt',recovered['analysisAttempts']==2 and not recovered['retryable'])
    api('POST',f'/api/diagnostics/{failed["id"]}/retry',owner,code=409,direct=True)
    invalid_doc=upload(owner,'too short','invalid.txt')
    invalid_state=wait_status(owner,invalid_doc['id'],'FAILED')
    check('permanent extraction failure does not permit retries',invalid_state['failureCode']=='INVALID_DOCUMENT' and not invalid_state['retryable'])
    api('POST',f'/api/diagnostics/{invalid_doc["id"]}/retry',owner,code=409,direct=True)
    _,manual=api('POST','/api/diagnostics/conversations',owner,{'title':'Manual deletion','scanIds':[first['id']]},code=201)
    api('DELETE',f'/api/diagnostics/conversations/{manual["id"]}',other,code=404)
    api('DELETE',f'/api/diagnostics/conversations/{manual["id"]}',owner,code=204)
    api('GET',f'/api/diagnostics/conversations/{manual["id"]}',owner,code=404)
    check('owner can delete a standalone conversation')
    api('DELETE',f'/api/diagnostics/{second["id"]}',owner,code=202)
    api('GET',path,owner,code=404)
    check('source deletion removes dependent conversation immediately',smoke.sql(f'SELECT count(*) FROM diagnostic.document_turns WHERE conversation_id={cid}')=='0')
    api('GET',f'/api/diagnostics/{separate["id"]}/status',other,code=200)
    check('source deletion does not affect another user workspace')
    print('RESULT',len(smoke.passed),'passed',flush=True)

if __name__=='__main__': main()
