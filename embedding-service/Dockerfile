FROM python:3.11-slim

WORKDIR /app
ENV HF_HOME=/opt/huggingface
ENV OMP_NUM_THREADS=2
ENV MKL_NUM_THREADS=2

# Install dependencies first — Docker layer caching means this layer
# is reused on rebuilds unless requirements.txt actually changes
COPY requirements.txt .
RUN pip install --no-cache-dir --timeout 120 --retries 5 --index-url https://download.pytorch.org/whl/cpu torch==2.16.0 \
    && pip install --no-cache-dir --timeout 120 --retries 5 -r requirements.txt

# Pre-download the model into the image at build time, not at first request.
# Without this, the very first container start would pause for ~30s
# downloading ~80MB from HuggingFace — this bakes it into the image instead.
RUN python -c "from sentence_transformers import SentenceTransformer; \
    SentenceTransformer('sentence-transformers/all-MiniLM-L6-v2', revision='1110a243fdf4706b3f48f1d95db1a4f5529b4d41', trust_remote_code=False)"

COPY main.py .
RUN chown -R 10001:10001 /opt/huggingface
ENV HF_HUB_OFFLINE=1
USER 10001:10001

EXPOSE 8086

CMD ["uvicorn", "main:app", "--host", "0.0.0.0", "--port", "8086"]