"""Local-only Alpha API; optional vision and deterministic assistant."""
from hashlib import sha256
from io import BytesIO
import os
import time
import hmac
from datetime import datetime, timezone
from contextlib import asynccontextmanager
from uuid import UUID, uuid4
from typing import Literal
from secrets import token_urlsafe
from fastapi import FastAPI, File, Form, Header, HTTPException, UploadFile, Request
from PIL import Image, UnidentifiedImageError
from pydantic import BaseModel, Field, ConfigDict, field_validator
from starlette.concurrency import run_in_threadpool
from . import vision, assistant, sources
from .storage import State
from .body_limit import BodyLimit

MAX_BYTES = 5 * 1024 * 1024
MAX_PIXELS = 20_000_000

users = {}
sessions = {}
analyses = {}
keys = {}
inflight = {}
attempts = {}
guest_windows = {}
conversations = {}
MAX_TURNS = 20
state = State({name:globals()[name] for name in ("users","sessions","analyses","keys","inflight","conversations","attempts","guest_windows")})

def staging():
    return os.getenv("APP_ENV","local") == "staging"

def check_config():
    if os.getenv("APP_ENV","local") not in ("local","staging"):
        raise RuntimeError("Unsupported APP_ENV")
    if staging() and (not os.getenv("DATABASE_URL") or len(os.getenv("ALPHA_INVITE_CODE","")) < 32):
        raise RuntimeError("Staging requires database and strong invite code")
    if os.getenv("DEPLOY_TARGET")=="render":
        if not staging() or vision.provider()!="mock":
            raise RuntimeError("Hosted Alpha must use closed staging and mock AI")
        from urllib.parse import urlsplit
        dsn=urlsplit(os.environ["DATABASE_URL"])
        if dsn.scheme not in ("postgresql","postgres") or not dsn.hostname:
            raise RuntimeError("Invalid database configuration")
    if vision.provider() not in ("mock","openai"):
        raise RuntimeError("Invalid AI provider")
    if vision.provider()=="openai" and (not os.getenv("OPENAI_API_KEY") or not os.getenv("AI_MODEL")):
        raise RuntimeError("AI configuration missing")

@asynccontextmanager
async def lifespan(app):
    check_config()
    with state.locked():
        pass
    yield

app = FastAPI(title="Second Eye Alpha", version="0.5.1", lifespan=lifespan,
              docs_url=None if staging() else "/docs",
              redoc_url=None if staging() else "/redoc",
              openapi_url=None if staging() else "/openapi.json")

@app.middleware("http")
async def guard(request: Request, call_next):
    from starlette.responses import JSONResponse
    if staging() and request.url.scheme != "https" and not (os.getenv("DEPLOY_TARGET")=="render" and request.method=="GET" and request.url.path=="/api/v1/health"):
        return JSONResponse({"detail":{"code":"HTTPS_REQUIRED"}},status_code=400)
    size=request.headers.get("content-length")
    if size is not None:
        try:
            if int(size)>6*1024*1024 or int(size)<0:
                return JSONResponse({"detail":{"code":"BODY_TOO_LARGE"}},status_code=413)
        except ValueError:
            return JSONResponse({"detail":{"code":"INVALID_LENGTH"}},status_code=400)
    response=await call_next(request)
    response.headers["Cache-Control"]="no-store"
    response.headers["X-Content-Type-Options"]="nosniff"
    return response

app.add_middleware(BodyLimit)

def digest(token):
    return sha256(token.encode()).hexdigest()

def purge_expired():
    now=time.time()
    expired={v["id"] for v in users.values() if v["expires"]<=now}
    for k in list(users):
        if users[k]["id"] in expired:
            del users[k]
    for sid in list(sessions):
        if sessions[sid] in expired: del sessions[sid]
    for aid in list(analyses):
        if analyses[aid][0] in expired:
            del analyses[aid]
            conversations.pop(aid,None)
    for mapping in (keys,inflight,attempts):
        for k in list(mapping):
            if k.split(":",1)[0] in expired: del mapping[k]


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
    with state.locked():
        row = users.get(digest(auth[7:])) if auth.startswith("Bearer ") and len(auth)<256 else None
        user = row["id"] if row and row["expires"]>time.time() else None
    if not user:
        fail(401, "UNAUTHORIZED")
    return user

@app.get("/api/v1/health")
def health():
    return {"status": "ok", "provider": vision.provider(), "version": "0.5.1"}

@app.post("/api/v1/auth/guest", response_model=Guest, status_code=201)
def guest(x_alpha_invite: str = Header(default="")):
    if staging():
        secret=os.getenv("ALPHA_INVITE_CODE","")
        if len(secret)<32 or len(x_alpha_invite)>256 or not hmac.compare_digest(secret.encode(), x_alpha_invite.encode()):
            fail(403,"INVITE_REQUIRED")
    token=token_urlsafe(32)
    with state.locked():
        purge_expired()
        if staging():
            minute=str(int(time.time()//60))
            count=guest_windows.get(minute,0)
            if count>=10 or len(users)>=100:
                fail(429,"GUEST_LIMIT")
            guest_windows.clear()
            guest_windows[minute]=count+1
        users[digest(token)]={"id":str(uuid4()),"expires":time.time()+86400}
    return Guest(access_token=token)

@app.post("/api/v1/sessions", status_code=201)
def session(authorization: str = Header(default="")):
    user = owner(authorization)
    sid = str(uuid4())
    with state.locked():
        if staging() and sum(v==user for v in sessions.values())>=10:
            fail(429,"SESSION_LIMIT")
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
        with state.locked():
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
        key = user + ":" + str(idempotency_key)
        with state.locked():
            if key in keys:
                previous, aid = keys[key]
                if previous != fingerprint:
                    fail(409, "IDEMPOTENCY_CONFLICT")
                return Accepted(analysis_id=aid, status="completed")
            if key in inflight and time.time()-inflight[key]<300:
                fail(409,"ANALYSIS_IN_PROGRESS")
            if staging():
                for stale in [k for k,v in inflight.items() if time.time()-v>=300]:
                    inflight.pop(stale,None)
                today=datetime.now(timezone.utc).date().isoformat()
                bucket=user+":"+today
                if attempts.get(bucket,0)>=5 or len(analyses)+len(inflight)>=500:
                    fail(429,"ANALYSIS_LIMIT")
                if any(k.startswith(user+":") and time.time()-v<300 for k,v in inflight.items()):
                    fail(429,"ANALYSIS_IN_PROGRESS")
                attempts[bucket]=attempts.get(bucket,0)+1
            inflight[key]=time.time()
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
            with state.locked():
                if not any(v["id"]==user and v["expires"]>time.time() for v in users.values()):
                    fail(401,"UNAUTHORIZED")
                aid = str(uuid4())
                conversations[aid] = {"locale": locale, "risk": result["safety"]["level"], "turns": [], "keys": {}}
                analyses[aid] = (user, {"analysis_id": aid, "schema_version": 1,
                    "status": "completed", "result": result})
                keys[key] = (fingerprint, aid)
            return Accepted(analysis_id=aid, status="completed")
        finally:
            with state.locked():
                inflight.pop(key,None)
    finally:
        await image.close()

@app.get("/api/v1/analyses/{analysis_id}")
def get_analysis(analysis_id: UUID, authorization: str = Header(default="")):
    user = owner(authorization)
    with state.locked():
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
    with state.locked():
        _,ctx=owned_context(analysis_id,authorization)
        return {"messages":list(ctx["turns"]),"risk":ctx["risk"]}

@app.post("/api/v1/analyses/{analysis_id}/messages")
def ask(analysis_id: UUID, question: Question, authorization: str = Header(default="")):
    with state.locked():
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
    with state.locked():
        result,ctx=owned_context(analysis_id,authorization)
        return assistant.guide(result,ctx["locale"],ctx["risk"])

@app.get("/api/v1/sources")
def manufacturer_sources(brand: str = "", model: str = "", region: str = "US"):
    if len(brand)>80 or len(model)>100 or len(region)>8:
        fail(422,"INVALID_SOURCE_QUERY")
    return sources.lookup(brand,model,region)
