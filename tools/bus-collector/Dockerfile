FROM python:3.12-slim

ENV PYTHONUNBUFFERED=1 \
    DATA_DIR=/data

WORKDIR /app
COPY collector.py conditions.py ./

VOLUME ["/data"]

HEALTHCHECK --interval=60s --timeout=10s --start-period=120s --retries=3 \
    CMD ["python", "collector.py", "health"]

CMD ["python", "collector.py"]
