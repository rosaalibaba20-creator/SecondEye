"""Explicit HTTPS smoke test; mock-only, synthetic JPEG, no secrets in output."""
import os
from io import BytesIO
from uuid import uuid4
from urllib.parse import urlsplit
import httpx
from PIL import Image

def run():
    url=os.environ["SECOND_EYE_BASE_URL"].rstrip("/")+"/"
    parsed=urlsplit(url)
    if parsed.scheme!="https" or not parsed.hostname or parsed.username or parsed.password or parsed.query or parsed.fragment or parsed.path!="/api/v1/":
        raise ValueError("Use an HTTPS /api/v1/ URL")
    invite=os.environ["ALPHA_INVITE_CODE"]
    ca=os.getenv("SMOKE_TEST_CA")
    if ca and parsed.hostname not in ("localhost","127.0.0.1"):
        raise ValueError("Custom test CA only for local CI")
    import ssl
    verify=ssl.create_default_context(cafile=ca) if ca else True
    with httpx.Client(base_url=url,timeout=90,verify=verify,follow_redirects=False) as c:
        def expect(r,code,label):
            if r.status_code!=code:
                raise RuntimeError(f"{label}: expected {code}, got {r.status_code}")
            print(f"{label}: HTTP {code}")
            return r.json()
        health=expect(c.get("health"),200,"TLS/health")
        if health["provider"]!="mock": raise RuntimeError("Refusing paid AI smoke test")
        expect(c.post("auth/guest"),403,"Missing invitation")
        token=expect(c.post("auth/guest",headers={"X-Alpha-Invite":invite}),201,"Guest")["access_token"]
        h={"Authorization":"Bearer "+token}
        sid=expect(c.post("sessions",headers=h),201,"Session")["session_id"]
        b=BytesIO(); Image.new("RGB",(24,24),"gray").save(b,"JPEG")
        headers={**h,"Idempotency-Key":str(uuid4())}
        def send():
            return c.post("analyses",headers=headers,data={"session_id":sid,"locale":"fa-IR","intent":"identify"},files={"image":("synthetic.jpg",b.getvalue(),"image/jpeg")})
        a=expect(send(),202,"Synthetic JPEG")["analysis_id"]
        assert expect(send(),202,"Retry")["analysis_id"]==a
        p="analyses/"+a
        assert expect(c.get(p,headers=h),200,"Result")["result"]["is_mock"]
        expect(c.get(p),401,"Anonymous result denied")
        assert expect(c.post(p+"/messages",headers=h,json={"text":"دود","request_id":str(uuid4())}),200,"Safety")["risk"]=="emergency"
        assert expect(c.get(p+"/guide",headers=h),200,"Guide")["status"]=="blocked"
        print("HTTPS mock flow PASS")

if __name__=="__main__":
    run()
