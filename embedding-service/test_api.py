import unittest
import numpy as np
from fastapi.testclient import TestClient
from main import app, model_holder, inference_slots

class FixtureModel:
    def encode(self, text, **kwargs):
        if text == 'throw': raise RuntimeError('synthetic confidential text')
        return np.ones((len(text), 384)) if isinstance(text,list) else np.ones(384)

class EmbeddingContractTest(unittest.TestCase):
    def setUp(self):
        model_holder['model'] = FixtureModel()
        self.client = TestClient(app)

    def tearDown(self):
        model_holder.clear()

    def test_ready_and_not_ready(self):
        self.assertEqual(self.client.get('/health').status_code, 200)
        model_holder.clear()
        self.assertEqual(self.client.get('/health').status_code, 503)
        self.assertEqual(self.client.post('/embed',json={'text':'synthetic'}).status_code,503)

    def test_valid_batch_and_dimension(self):
        r=self.client.post('/embed/batch',json={'texts':['synthetic one','synthetic two']})
        self.assertEqual(r.status_code,200)
        self.assertEqual((r.json()['count'],r.json()['dimension']),(2,384))

    def test_validation_is_bounded_and_redacted(self):
        for payload in [{'texts':['x']*65},{'texts':['x'*8001]},{'texts':[]}]:
            r=self.client.post('/embed/batch',json=payload)
            self.assertEqual(r.status_code,422)
            self.assertEqual(r.json(),{'detail':'Invalid embedding request'})

    def test_provider_failure_does_not_expose_text(self):
        r=self.client.post('/embed',json={'text':'throw'})
        self.assertEqual(r.status_code,500)
        self.assertNotIn('confidential',r.text)

    def test_concurrency_saturation(self):
        inference_slots.acquire(); inference_slots.acquire()
        try:
            self.assertEqual(self.client.post('/embed',json={'text':'synthetic'}).status_code,429)
        finally:
            inference_slots.release(); inference_slots.release()

if __name__=='__main__': unittest.main()
