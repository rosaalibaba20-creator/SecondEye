"""Local-only Alpha API. No external AI, no durable storage, no production auth."""
from hashlib import sha256
from io import BytesIO
from threading import RLock
from uuid import UUID, uuid4
from typing import Literal
from secrets import token_urlsafe
from fastapi import FastAPI, File, Form, Header, HTTPException, UploadFile
from PIL import Image, UnidentifiedImageError
from pydantic import BaseModel
from starlette.concurrency import run_in_threadpool
from . import vision

MAX_BYTES = 5 * 1024 * 1024
MAX_PIXELS = 20_000_000
app = FastAPI(title="Second Eye Alpha (local only)", version="0.2.0")
lock = RLock()
users = {}
sessions = {}
analyses = {}
keys = {}
inflight = set()

class Guest(BaseModel):
    access_token: str
    token_type: str = "bearer"

class Accepted(BaseModel):
    analysis_id: str
    status: str
    poll_after_ms: int = 0

def fail(status, code):
    raise HTTPException(status, detail={"code": code})

def owner(auth):
    with lock:
        user = users.get(auth.removeprefix("Bearer ")) if auth.startswith("Bearer ") else None
    if not user:
        fail(401, "UNAUTHORIZED")
    return user

@app.get("/api/v1/health")
def health():
    return {"status": "ok", "provider": vision.provider(), "version": "0.2.0"}

@app.post("/api/v1/auth/guest", response_model=Guest, status_code=201)
def guest():
    token = token_urlsafe(32)
    with lock:
        users[token] = str(uuid4())
    return Guest(access_token=token)

@app.post("/api/v1/sessions", status_code=201)
def session(authorization: str = Header(default="")):
    user = owner(authorization)
    sid = str(uuid4())
    with lock:
        sessions[sid] = user
    return {"session_id": sid}

def mock_result(locale):
    fa = locale == "fa-IR"
    return {
        "device": {"category": "unknown", "display_name": "دستگاه نامشخص" if fa else "Unknown device", "brand": None, "model": None, "identification_status": "not_analyzed"},
        "summary": "این پاسخ نمونه است. تصویر با هوش مصنوعی تحلیل نشده است." if fa else "This is a mock response. No AI analyzed the image.",
        "evidence": [], "controls": [], "steps": [], "sources": [],
        "guidance_status": "needs_more_information",
        "safety": {"level": "unknown", "block_guide": True, "message": "راهنمای عملی در حالت آزمایشی ارائه نمی‌شود." if fa else "Operational guidance is unavailable in mock mode."},
        "next_action": "none", "is_mock": True,
    }

@app.post("/api/v1/analyses", response_model=Accepted, status_code=202)
async def create_analysis(image: UploadFile = File(...), session_id: UUID = Form(...),
                          locale: Literal["fa-IR", "en-US"] = Form(...),
                          intent: Literal["identify"] = Form(...),
                          idempotency_key: UUID = Header(...), authorization: str = Header(default="")):
    try:
        user = owner(authorization)
        sid = str(session_id)
        with lock:
            if sessions.get(sid) != user:
                fail(404, "NOT_FOUND")
        if image.content_type != "image/jpeg":
            fail(415, "INVALID_IMAGE_TYPE")
        data = await image.read(MAX_BYTES + 1)
        if len(data) > MAX_BYTES:
            fail(413, "IMAGE_TOO_LARGE")
        try:
            with Image.open(BytesIO(data)) as im:
                if im.format != "JPEG":
                    fail(415, "INVALID_IMAGE_TYPE")
                if im.width * im.height > MAX_PIXELS:
                    fail(413, "IMAGE_TOO_LARGE")
                im.load()
        except (UnidentifiedImageError, OSError, ValueError, Image.DecompressionBombError):
            fail(422, "INVALID_IMAGE")
        fingerprint = sha256(data + f"|{sid}|{locale}|{intent}".encode()).hexdigest()
        key = (user, str(idempotency_key))
        with lock:
            if key in keys:
                previous, aid = keys[key]
                if previous != fingerprint:
                    fail(409, "IDEMPOTENCY_CONFLICT")
                return Accepted(analysis_id=aid, status="completed")
            if key in inflight:
                fail(409, "ANALYSIS_IN_PROGRESS")
            inflight.add(key)
        try:
            mode = vision.provider()
            if mode == "mock":
                result = mock_result(locale)
            elif mode == "openai":
                try:
                    obs = await run_in_threadpool(vision.request_observation, data)
                    result = vision.safe_result(obs, locale)
                except vision.CallLimit:
                    fail(429, "AI_CALL_LIMIT")
                except (vision.VisionError, OSError, ValueError):
                    fail(503, "AI_UNAVAILABLE")
            else:
                fail(503, "AI_UNAVAILABLE")
            with lock:
                aid = str(uuid4())
                analyses[aid] = (user, {"analysis_id": aid, "schema_version": 1,
                    "status": "completed", "result": result})
                keys[key] = (fingerprint, aid)
            return Accepted(analysis_id=aid, status="completed")
        finally:
            with lock:
                inflight.discard(key)
    finally:
        await image.close()

@app.get("/api/v1/analyses/{analysis_id}")
def get_analysis(analysis_id: UUID, authorization: str = Header(default="")):
    user = owner(authorization)
    with lock:
        row = analyses.get(str(analysis_id))
        if not row or row[0] != user:
            fail(404, "NOT_FOUND")
        return row[1]
