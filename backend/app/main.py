"""Local-only Alpha API; optional vision and deterministic assistant."""
from hashlib import sha256
from io import BytesIO
from threading import RLock
from uuid import UUID, uuid4
from typing import Literal
from secrets import token_urlsafe
from fastapi import FastAPI, File, Form, Header, HTTPException, UploadFile
from PIL import Image, UnidentifiedImageError
from pydantic import BaseModel, Field, ConfigDict, field_validator
from starlette.concurrency import run_in_threadpool
from . import vision, assistant, sources

MAX_BYTES = 5 * 1024 * 1024
MAX_PIXELS = 20_000_000
app = FastAPI(title="Second Eye Alpha (local only)", version="0.4.0")
lock = RLock()
users = {}
sessions = {}
analyses = {}
keys = {}
inflight = set()
conversations = {}
MAX_TURNS = 20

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
    return {"status": "ok", "provider": vision.provider(), "version": "0.4.0"}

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
                conversations[aid] = {"locale": locale, "risk": result["safety"]["level"], "turns": [], "keys": {}}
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

class Question(BaseModel):
    model_config = ConfigDict(extra="forbid")
    text: str = Field(min_length=1, max_length=500)
    request_id: UUID

    @field_validator("text")
    @classmethod
    def nonblank(cls, value):
        value=value.strip()
        if not value:
            raise ValueError("Empty question")
        return value

def owned_context(analysis_id, authorization):
    user=owner(authorization)
    aid=str(analysis_id)
    row=analyses.get(aid)
    if not row or row[0]!=user:
        fail(404,"NOT_FOUND")
    return row[1]["result"],conversations[aid]

@app.get("/api/v1/analyses/{analysis_id}/messages")
def list_messages(analysis_id: UUID, authorization: str = Header(default="")):
    with lock:
        _,ctx=owned_context(analysis_id,authorization)
        return {"messages":list(ctx["turns"]),"risk":ctx["risk"]}

@app.post("/api/v1/analyses/{analysis_id}/messages")
def ask(analysis_id: UUID, question: Question, authorization: str = Header(default="")):
    with lock:
        result,ctx=owned_context(analysis_id,authorization)
        key=str(question.request_id)
        if key in ctx["keys"]:
            prev=ctx["keys"][key]
            if prev["question"]!=question.text:
                fail(409,"IDEMPOTENCY_CONFLICT")
            if ctx["risk"] in ("high","emergency"):
                topic,answer=assistant.reply(result,question.text,ctx["locale"],ctx["risk"])
                return {**prev,"topic":topic,"answer":answer,"risk":ctx["risk"]}
            return prev
        risk=assistant.risk_max(ctx["risk"],assistant.question_risk(question.text))
        ctx["risk"]=risk
        topic,answer=assistant.reply(result,question.text,ctx["locale"],risk)
        reply={"request_id":key,"question":question.text,"answer":answer,"topic":topic,"risk":risk,"block_guide":True,"mode":"rules"}
        if len(ctx["turns"])>=MAX_TURNS:
            if risk in ("high","emergency"):
                return reply
            fail(429,"CHAT_LIMIT")
        ctx["turns"].append(reply)
        ctx["keys"][key]=reply
        return reply

@app.get("/api/v1/analyses/{analysis_id}/guide")
def get_guide(analysis_id: UUID, authorization: str = Header(default="")):
    with lock:
        result,ctx=owned_context(analysis_id,authorization)
        return assistant.guide(result,ctx["locale"],ctx["risk"])

@app.get("/api/v1/sources")
def manufacturer_sources(brand: str = "", model: str = "", region: str = "US"):
    if len(brand)>80 or len(model)>100 or len(region)>8:
        fail(422,"INVALID_SOURCE_QUERY")
    return sources.lookup(brand,model,region)
