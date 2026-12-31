from fastapi.testclient import TestClient
from app import main
import pytest

def test_hosted_config_fails_closed(monkeypatch):
    monkeypatch.setenv("DEPLOY_TARGET","render")
    monkeypatch.setenv("APP_ENV","local")
    with pytest.raises(RuntimeError): main.check_config()
    monkeypatch.setenv("APP_ENV","staging")
    monkeypatch.setenv("DATABASE_URL","postgresql://test@localhost/test")
    monkeypatch.setenv("ALPHA_INVITE_CODE","x"*40)
    monkeypatch.setenv("AI_PROVIDER","openai")
    with pytest.raises(RuntimeError): main.check_config()
    monkeypatch.setenv("AI_PROVIDER","mock")
    main.check_config()

def test_internal_health_only(monkeypatch):
    monkeypatch.setenv("DEPLOY_TARGET","render")
    monkeypatch.setenv("APP_ENV","staging")
    c=TestClient(main.app)
    assert c.get("/api/v1/health").status_code==200
    assert c.post("/api/v1/auth/guest",headers={"X-Forwarded-Proto":"https"}).status_code==400

def test_stream_without_content_length():
    c=TestClient(main.app)
    def chunks():
        for _ in range(7): yield b"x"*(1024*1024)
    r=c.post("/api/v1/auth/guest",content=chunks())
    assert r.status_code==413
