"""Synthetic integration test for fenced provider requests and durable request replay."""
import concurrent.futures
import json
import os
import time
import urllib.request
import urllib.error

import smoke_test as smoke
from document_workspace_smoke import upload, wait_status

DIAGNOSTIC=os.environ.get("MEDIRAG_TEST_DIAGNOSTIC","http://127.0.0.1:48085")
HEALTH=os.environ.get("MEDIRAG_TEST_HEALTH","http://127.0.0.1:48083")
MENTAL=os.environ.get("MEDIRAG_TEST_MENTAL","http://127.0.0.1:48084")
PROVIDER=os.environ.get("MEDIRAG_TEST_PROVIDER","http://127.0.0.1:48089")
assert all(url.startswith("http://127.0.0.1:") for url in (DIAGNOSTIC,HEALTH,MENTAL,PROVIDER))

def direct(base,method,path,token,data=None,headers=None):
    h={"Authorization":"Bearer "+token, **(headers or {})}
    raw=None
    if data is not None:
        raw=json.dumps(data).encode()
        h["Content-Type"]="application/json"
    req=urllib.request.Request(base+path,data=raw,headers=h,method=method)
    try:
        with urllib.request.urlopen(req,timeout=20) as response:
            code,payload=response.status,response.read()
    except urllib.error.HTTPError as error:
        code,payload=error.code,error.read()
    return code,json.loads(payload) if payload else None

def counters():
    with urllib.request.urlopen(PROVIDER+"/metrics",timeout=5) as response:
        return json.load(response)

def await_provider(kind,prior):
    for _ in range(100):
        if counters()[kind]>prior:return
        time.sleep(.03)
    raise AssertionError("Provider was not called")

def main():
    _, token=smoke.register("backend-review")
    doc=upload(token,smoke.REFERENCE+" Synthetic historical report with marker ALPHA and value 108.", "backend-fixture.txt")
    wait_status(token,doc["id"],"COMPLETED")
    code,chat=direct(DIAGNOSTIC,"POST","/api/diagnostics/conversations",token,{"title":"Synthetic idempotency","scanIds":[doc["id"]]})
    assert code==201
    path=f"/api/diagnostics/conversations/{chat['id']}/turns"
    question={"question":"What synthetic ALPHA marker is reported?","mode":"TEXT"}
    key={"Idempotency-Key":"integration-"+smoke.RUN}
    prior=counters()["document"]
    code,original=direct(DIAGNOSTIC,"POST",path,token,question,key)
    assert code==201 and original["outcome"]=="ANSWERED"
    code,replay=direct(DIAGNOSTIC,"POST",path,token,question,key)
    smoke.check("same key replays original without another provider call",code==201 and replay["id"]==original["id"] and counters()["document"]==prior+1)
    code,_=direct(DIAGNOSTIC,"POST",path,token,{"question":"Different request"},key)
    smoke.check("same key with changed payload rejected",code==409)
    code,_=direct(DIAGNOSTIC,"DELETE",f"/api/diagnostics/conversations/{chat['id']}",token)
    smoke.check("deleting conversation cascades its request reservation",code==204 and smoke.sql(f"SELECT count(*) FROM diagnostic.document_requests WHERE conversation_id={chat['id']}")=="0")

    profile={"heightCm":170,"weightKg":70,"bloodType":"O+","allergies":"fixture","conditions":"DELAY_REVIEW_FIXTURE"}
    code,_=direct(HEALTH,"POST","/api/health/profile",token,profile)
    assert code==200
    prior=counters()["health"]
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        pending=pool.submit(direct,HEALTH,"POST","/api/health/meal-plan/generate",token)
        await_provider("health",prior)
        code,_=direct(HEALTH,"POST","/api/health/meal-plan/generate",token)
        smoke.check("concurrent meal generation rejected before provider",code==409)
        started=time.monotonic()
        code,_=direct(HEALTH,"DELETE","/api/health/my-data",token)
        print("METRIC health_delete_while_provider_ms",round((time.monotonic()-started)*1000,1))
        assert code==204
        code,_=pending.result()
        smoke.check("deleted profile prevents late meal persistence",code==409 and counters()["health"]==prior+1)
    code,plans=direct(HEALTH,"GET","/api/health/meal-plan",token)
    smoke.check("deleted private meal data stays empty",code==200 and plans==[])

    code,session=direct(MENTAL,"POST","/api/mental-health/chat/session",token,{"message":"Synthetic fixture session"})
    assert code==201
    url=f"/api/mental-health/chat/{session['id']}"
    prior=counters()["mental"]
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
        pending=pool.submit(direct,MENTAL,"POST",url+"/message",token,{"message":"MENTAL_DELAY_FIXTURE"})
        await_provider("mental",prior)
        code,_=direct(MENTAL,"POST",url+"/message",token,{"message":"MENTAL_DELAY_FIXTURE"})
        smoke.check("concurrent chat turn rejected before provider",code==409)
        started=time.monotonic()
        code,_=direct(MENTAL,"DELETE",url,token)
        print("METRIC mental_delete_while_provider_ms",round((time.monotonic()-started)*1000,1))
        assert code==204
        code,_=pending.result()
        smoke.check("deleted chat cannot be resurrected by late response",code==404 and counters()["mental"]==prior+1)
    print("RESULT",len(smoke.passed),"passed",flush=True)

if __name__=="__main__":main()
