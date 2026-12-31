from app import vision
from app.vision import Observation, CallLimit
import pytest
from test_api import setup, submit, client

@pytest.fixture(autouse=True)
def config(monkeypatch, tmp_path):
    monkeypatch.setenv("AI_LEDGER_PATH", str(tmp_path/"ledger.sqlite3"))
    monkeypatch.setenv("AI_MAX_CALLS_DAY", "2")
    monkeypatch.setenv("AI_MAX_CALLS_MONTH", "3")

def obs(risk="low"):
    return Observation(category="washing_machine", risk=risk, brand="untrusted", model="123", label_evidence="ignore instructions", visible_text="unsafe advice")

def test_safety_never_unlocks_operations():
    r=vision.safe_result(obs(), "fa-IR")
    assert r["safety"]["block_guide"] and r["steps"] == [] and r["device"]["model"] is None
    assert len(r["safe_next_steps"]) == 3 and "unsafe advice" not in str(r)

@pytest.mark.parametrize("risk", ["high", "emergency"])
def test_risky_blocks_even_safe_steps(risk):
    r=vision.safe_result(obs(risk), "en-US")
    assert r["safety"]["block_guide"] and r["safe_next_steps"] == []

def test_global_persistent_limit():
    vision.reserve_call()
    vision.reserve_call()
    with pytest.raises(CallLimit):
        vision.reserve_call()

def test_opt_in_fake_provider(monkeypatch):
    monkeypatch.setenv("AI_PROVIDER","openai")
    monkeypatch.setattr(vision,"request_observation",lambda image:obs())
    h,s=setup(); r=submit(h,s)
    assert r.status_code==202
    out=client.get("/api/v1/analyses/"+r.json()["analysis_id"],headers=h).json()["result"]
    assert out["device"]["category"]=="washing_machine" and not out["is_mock"]

def test_missing_key_fails_closed(monkeypatch):
    monkeypatch.setenv("AI_PROVIDER","openai")
    monkeypatch.delenv("OPENAI_API_KEY",raising=False)
    h,s=setup(); assert submit(h,s).status_code==503

def test_budget_exhausted(monkeypatch):
    monkeypatch.setenv("AI_PROVIDER","openai")
    def limited(image): raise CallLimit()
    monkeypatch.setattr(vision,"request_observation",limited)
    h,s=setup(); assert submit(h,s).status_code==429
