"""Synthetic loopback provider used only by the integration test. Never deploy."""
import json
import base64
import hashlib
import time
import re
import os
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

FAILED_ONCE = set()
FAILURE_LOCK = threading.Lock()
COUNTS = {"document":0,"health":0,"mental":0,"vision":0,"other":0}

EXCERPT = "Synthetic reference documents the fictional marker ALPHA for a test fixture."

class Handler(BaseHTTPRequestHandler):
    def log_message(self, *_args):
        pass

    def do_GET(self):
        if self.path != "/metrics":
            self.send_error(404)
            return
        with FAILURE_LOCK:
            data = json.dumps(COUNTS).encode()
        self.send_response(200)
        self.send_header("Content-Type","application/json")
        self.send_header("Content-Length",str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def count(self,kind):
        with FAILURE_LOCK:
            COUNTS[kind] += 1

    def do_POST(self):
        if self.headers.get('Transfer-Encoding', '').lower() == 'chunked':
            chunks = []
            while True:
                count = int(self.rfile.readline().strip().split(b';', 1)[0], 16)
                if not count:
                    self.rfile.readline()
                    break
                chunks.append(self.rfile.read(count))
                self.rfile.read(2)
            raw = b''.join(chunks)
        else:
            raw = self.rfile.read(int(self.headers['Content-Length']))
        body = json.loads(raw)
        content = body['messages'][-1]['content']
        if isinstance(content, list):
            self.count('vision')
            context = json.loads(content[0]['text'])
            observations = []
            images = [part for part in content if part.get('type') == 'image_url']
            for i, part in enumerate(images):
                mime, encoded = part['image_url']['url'].split(',',1)
                original = base64.b64decode(encoded, validate=True)
                digest = re.search(r'expected-sha=([0-9a-f]{64})', context['question'])
                exact = digest is None or hashlib.sha256(original).hexdigest() == digest.group(1)
                if exact and original.startswith(b'\x89PNG\r\n\x1a\n') and mime == 'data:image/png;base64':
                    observations.append({'imageId':i+1,'observation':'Synthetic fixture original PNG received.'})
            sources=context['textSources']
            selected=next((s for s in sources if 'ALPHA' in s['content']),None)
            result={'observations':observations,'citations':[]}
            if selected:
                result.update(answer='The synthetic report mentions ALPHA.',citations=[{'sourceId':selected['sourceId'],'excerpt':selected['content'][:500]}])
            if 'invalid-visual' in context['question']: result['observations']=[{'imageId':99,'observation':'invalid source'}]
            self.respond(result)
            return
        if isinstance(content, str) and content.startswith('{'):
            context = json.loads(content)
            if 'sources' in context and 'question' in context:
                self.count('document')
                question = context['question']
                if 'cancel-fixture' in question: time.sleep(3)
                # The synthetic fixture selects deterministic text; real providers remain untested.
                sources = context['sources']
                marker = 'BETA' if 'BETA' in question or any('BETA' in t['question'] for t in context['history']) else 'ALPHA'
                selected = next((x for x in sources if marker in x['content']), None)
                if 'orbital velocity' in question: selected=None
                result = {'answer': 'The selected synthetic report mentions '+marker+'.', 'citations': []}
                if selected:
                    result['citations'].append({'sourceId': selected['sourceId'], 'excerpt': selected['content'][:500]})
                if 'fabricate-test-citation' in question and result['citations']:
                    result['citations'][0]['sourceId'] = -1
                self.respond(result)
                return
        if isinstance(content,str) and "Generate a one-day meal plan" in content:
            self.count("health")
            if "DELAY_REVIEW_FIXTURE" in content: time.sleep(3)
            self.respond({"totalCalories":1000,"proteinG":50,"carbsG":100,"fatG":30,
                          "meals":{name:{"name":"Synthetic test","items":[]} for name in ("breakfast","lunch","dinner","snacks")}})
            return
        if isinstance(content,str) and "MENTAL_DELAY_FIXTURE" in content:
            self.count("mental")
            time.sleep(3)
            self.respond({"reply":"Synthetic response"})
            return
        self.count("other")
        if isinstance(content, str) and 'TRANSIENT_FIXTURE_' in content:
            marker = re.search(r'TRANSIENT_FIXTURE_[a-zA-Z0-9]+', content)
            if marker:
                with FAILURE_LOCK:
                    first = marker.group() not in FAILED_ONCE
                    FAILED_ONCE.add(marker.group())
                if first:
                    self.send_response(503)
                    self.send_header('Content-Length', '0')
                    self.end_headers()
                    return
        match = re.search(r'\[chunk ID (\d+)\]', content) if isinstance(content, str) else None
        result = {'summary': 'Synthetic fixture', 'overallConfidence': 0.5, 'findings': []}
        if match and EXCERPT in content:
            result['findings'].append({'condition':'Fictional marker ALPHA', 'confidence':0.5,
                'severity':'MILD','location':'Synthetic specimen','boundingBox':{'x':0,'y':0,'width':0,'height':0},
                'sourceChunkId':int(match[1]), 'evidenceExcerpt':EXCERPT})
        if 'fabricate-test-citation' in content and result['findings']:
            result['findings'][0]['sourceChunkId'] = -1
        self.respond(result)

    def respond(self, result):
        data = json.dumps({'choices':[{'message':{'content':json.dumps(result)}}]}).encode()
        self.send_response(200)
        self.send_header('Content-Type','application/json')
        self.send_header('Content-Length',str(len(data)))
        self.end_headers()
        self.wfile.write(data)

if __name__ == '__main__':
    ThreadingHTTPServer(('127.0.0.1', int(os.environ.get('MEDIRAG_FIXTURE_PORT', '18089'))), Handler).serve_forever()
