import logging
from contextlib import asynccontextmanager
from threading import BoundedSemaphore
from typing import List, Annotated
from fastapi import FastAPI, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field
from sentence_transformers import SentenceTransformer

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s %(name)s - %(message)s"
)
logger = logging.getLogger("embedding-service")

MODEL_NAME = "sentence-transformers/all-MiniLM-L6-v2"
MODEL_REVISION = "1110a243fdf4706b3f48f1d95db1a4f5529b4d41"
EMBEDDING_DIMENSION = 384

# Model is loaded once at startup and reused for every request.
# Loading it per-request would add several seconds of latency each time.
model_holder = {}
inference_slots = BoundedSemaphore(2)


@asynccontextmanager
async def lifespan(app: FastAPI):
    logger.info(f"Loading embedding model: {MODEL_NAME}")
    model_holder["model"] = SentenceTransformer(MODEL_NAME, revision=MODEL_REVISION, trust_remote_code=False)
    logger.info("Model loaded successfully. Embedding service ready.")
    yield
    logger.info("Shutting down embedding service.")
    model_holder.clear()


app = FastAPI(
    title="MediRAG Embedding Service",
    description="Generates vector embeddings for RAG retrieval",
    version="1.0.0",
    lifespan=lifespan,
)


@app.exception_handler(RequestValidationError)
async def validation_error(request: Request, exc: RequestValidationError):
    return JSONResponse(status_code=422, content={"detail": "Invalid embedding request"})


class EmbedRequest(BaseModel):
    text: str = Field(..., min_length=1, max_length=8000,
                       description="Text to embed. Long text should be "
                                   "chunked by the caller before sending.")


class EmbedResponse(BaseModel):
    embedding: List[float]
    dimension: int
    model: str


class BatchEmbedRequest(BaseModel):
    texts: List[Annotated[str, Field(min_length=1, max_length=8000)]] = Field(..., min_length=1, max_length=64,
                              description="Batch of texts to embed in one call. "
                                          "Used during knowledge base ingestion "
                                          "to avoid one HTTP round-trip per chunk.")


class BatchEmbedResponse(BaseModel):
    embeddings: List[List[float]]
    dimension: int
    model: str
    count: int


@app.get("/health")
def health_check():
    """Used by Docker healthcheck and diagnostic-service startup checks."""
    is_loaded = "model" in model_holder
    if not is_loaded:
        raise HTTPException(status_code=503, detail="Embedding model not ready")
    return {
        "status": "UP",
        "model": MODEL_NAME,
        "dimension": EMBEDDING_DIMENSION,
    }


@app.post("/embed", response_model=EmbedResponse)
def embed_text(request: EmbedRequest):
    """
    Embeds a single piece of text.
    Used at query time — e.g. embedding a patient's symptom description
    or a derived query string before running similarity search.
    """
    model = model_holder.get("model")
    if model is None:
        raise HTTPException(status_code=503, detail="Embedding model not loaded yet")

    if not inference_slots.acquire(blocking=False):
        raise HTTPException(status_code=429, detail="Embedding capacity exhausted")
    try:
        vector = model.encode(request.text, normalize_embeddings=True)
        return EmbedResponse(
            embedding=vector.tolist(),
            dimension=len(vector),
            model=MODEL_NAME,
        )
    except Exception as e:
        logger.error("Embedding generation failed")
        raise HTTPException(status_code=500, detail="Embedding generation failed")
    finally:
        inference_slots.release()


@app.post("/embed/batch", response_model=BatchEmbedResponse)
def embed_batch(request: BatchEmbedRequest):
    """
    Embeds multiple texts in a single call.
    Used during knowledge base ingestion — chunking a 50-page medical
    reference document produces dozens of chunks; batching avoids
    making 50+ separate HTTP calls from the Java side.
    """
    model = model_holder.get("model")
    if model is None:
        raise HTTPException(status_code=503, detail="Embedding model not loaded yet")

    if not inference_slots.acquire(blocking=False):
        raise HTTPException(status_code=429, detail="Embedding capacity exhausted")
    try:
        vectors = model.encode(request.texts, normalize_embeddings=True, batch_size=32)
        return BatchEmbedResponse(
            embeddings=[v.tolist() for v in vectors],
            dimension=vectors.shape[1],
            model=MODEL_NAME,
            count=len(vectors),
        )
    except Exception as e:
        logger.error("Batch embedding generation failed")
        raise HTTPException(status_code=500, detail="Batch embedding generation failed")
    finally:
        inference_slots.release()