from app import sources
from test_api import client

def test_portal_not_manual():
    result=client.get("/api/v1/sources").json()
    assert result["status"]=="no_verified_manual" and not result["manuals"]
    assert result["portals"][0]["kind"]=="manufacturer_portal"
    assert not result["model_confirmed"]

def test_unknown_brand_and_region():
    assert client.get("/api/v1/sources?brand=unknown").json()["portals"]==[]
    assert client.get("/api/v1/sources?region=ZZ").json()["portals"]==[]

def test_url_policy():
    for url in ("http://www.bosch-home.com/x","https://www.bosch-home.com.evil.example/x","https://evil.example@www.bosch-home.com/x","https://www.bosch-home.com:444/x"):
        assert not sources.safe_url(url,"Bosch")
    assert sources.safe_url(sources.PORTALS[0]["url"],"Bosch")

def test_exact_reviewed_match_only(monkeypatch):
    fixture={"brand":"Bosch","model":"TEST-FIXTURE","region":"US","url":sources.PORTALS[0]["url"],"reviewed":True,"version":"test","checked_on":"2027-01-01"}
    monkeypatch.setattr(sources,"MANUALS",(fixture,))
    assert sources.lookup("bosch","test-fixture")["manuals"]==[fixture]
    assert not sources.lookup("bosch","test")["manuals"]
    assert not sources.lookup("bosch","test-fixture","EU")["manuals"]
    monkeypatch.setattr(sources,"MANUALS",({**fixture,"reviewed":False},))
    assert not sources.lookup("bosch","test-fixture")["manuals"]

def test_query_limit():
    assert client.get("/api/v1/sources",params={"model":"x"*101}).status_code==422
