import os
from uuid import uuid4
import pytest
from fastapi.testclient import TestClient
from app import main, vision
from app.storage import reserve_ai
from test_api import submit, setup, client

def test_tokens_are_hashed(monkeypatch):
    h,_=setup()
    token=h["Authorization"][7:]
    assert token not in main.users
    assert main.digest(token) in main.users
    row=main.users[main.digest(token)]
    row["expires"]=0
    assert client.post("/api/v1/sessions",headers=h).status_code==401

def test_config_requires_db_and_invite(monkeypatch):
    monkeypatch.setenv("APP_ENV","staging")
    monkeypatch.delenv("DATABASE_URL",raising=False)
    with pytest.raises(RuntimeError): main.check_config()

def test_https_and_invite(monkeypatch):
    monkeypatch.setenv("APP_ENV","staging")
    monkeypatch.setenv("ALPHA_INVITE_CODE","x"*40)
    assert client.post("/api/v1/auth/guest").status_code==400
    https=TestClient(main.app,base_url="https://testserver")
    assert https.post("/api/v1/auth/guest").status_code==403
    assert https.post("/api/v1/auth/guest",headers={"X-Alpha-Invite":"x"*40}).status_code==201

@pytest.mark.skipif(not os.getenv("POSTGRES_TEST_URL"),reason="requires disposable PostgreSQL")
def test_postgres_persistence_and_budget(monkeypatch):
    import psycopg
    dsn=os.environ["POSTGRES_TEST_URL"]
    with psycopg.connect(dsn) as conn:
        conn.execute("DROP TABLE IF EXISTS alpha_state, ai_calls")
    monkeypatch.setenv("DATABASE_URL",dsn)
    h,s=setup()
    r=submit(h,s)
    assert r.status_code==202
    aid=r.json()["analysis_id"]
    # Simulate loss of process memory.
    for mapping in main.state.maps.values(): mapping.clear()
    assert client.get("/api/v1/analyses/"+aid,headers=h).status_code==200
    assert client.post("/api/v1/analyses/"+aid+"/messages",headers=h,json={"text":"مدل","request_id":str(uuid4())}).status_code==200
    assert len(client.get("/api/v1/analyses/"+aid+"/messages",headers=h).json()["messages"])==1
    assert reserve_ai(dsn,"2027-01-01",1,2)
    assert not reserve_ai(dsn,"2027-01-01",1,2)
    assert reserve_ai(dsn,"2027-01-02",1,2)
    assert not reserve_ai(dsn,"2027-01-03",1,2)

@pytest.mark.skipif(not os.getenv("POSTGRES_TEST_URL"),reason="requires disposable PostgreSQL")
def test_closed_staging_limits_and_persistent_risk(monkeypatch):
    import psycopg
    from io import BytesIO
    from PIL import Image
    dsn=os.environ["POSTGRES_TEST_URL"]
    with psycopg.connect(dsn) as conn:
        conn.execute("DROP TABLE IF EXISTS alpha_state, ai_calls")
    monkeypatch.setenv("DATABASE_URL",dsn)
    monkeypatch.setenv("APP_ENV","staging")
    monkeypatch.setenv("ALPHA_INVITE_CODE","z"*40)
    https=TestClient(main.app,base_url="https://testserver")
    assert https.post("/api/v1/auth/guest").status_code==403
    token=https.post("/api/v1/auth/guest",headers={"X-Alpha-Invite":"z"*40}).json()["access_token"]
    h={"Authorization":"Bearer "+token}
    sid=https.post("/api/v1/sessions",headers=h).json()["session_id"]
    b=BytesIO(); Image.new("RGB",(12,12)).save(b,format="JPEG")
    ids=[]
    def analyze(key):
        return https.post("/api/v1/analyses",headers={**h,"Idempotency-Key":key},
            data={"session_id":sid,"locale":"fa-IR","intent":"identify"},files={"image":("x.jpg",b.getvalue(),"image/jpeg")})
    key=str(uuid4())
    first=analyze(key); assert first.status_code==202
    assert analyze(key).json()["analysis_id"]==first.json()["analysis_id"]
    for _ in range(4):
        assert analyze(str(uuid4())).status_code==202
    assert analyze(str(uuid4())).status_code==429
    p="/api/v1/analyses/"+first.json()["analysis_id"]
    assert https.post(p+"/messages",headers=h,json={"text":"دود","request_id":str(uuid4())}).json()["risk"]=="emergency"
    assert https.get(p+"/guide",headers=h).json()["status"]=="blocked"
    with psycopg.connect(dsn) as conn:
        state=conn.execute("SELECT payload FROM alpha_state WHERE id=1").fetchone()[0]
        assert token not in str(state)
        assert main.digest(token) in state["users"]
