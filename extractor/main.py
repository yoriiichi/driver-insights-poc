"""Extraction sidecar: POST /extract turns raw SQL into canonical rules."""
import logging
import uuid

from fastapi import FastAPI, Request
from pydantic import BaseModel, Field

from parse import extract

logging.basicConfig(level=logging.INFO, format='{"level":"%(levelname)s","logger":"%(name)s","msg":"%(message)s"}')
log = logging.getLogger("extractor")

app = FastAPI(title="driver-insights-extractor")


class ExtractRequest(BaseModel):
    sql: str = Field(min_length=1, max_length=200_000)
    dialect: str = "postgres"


@app.middleware("http")
async def correlation(request: Request, call_next):
    cid = request.headers.get("x-correlation-id", str(uuid.uuid4()))
    response = await call_next(request)
    response.headers["x-correlation-id"] = cid
    return response


@app.get("/health")
def health():
    return {"status": "ok"}


@app.post("/extract")
def do_extract(req: ExtractRequest):
    result = extract(req.sql, req.dialect)
    log.info("extracted rules=%d status=%s", len(result.get("rules", [])), result["parse_status"])
    return result
