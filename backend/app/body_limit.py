"""Bound incoming body size even without Content-Length."""
import asyncio
from starlette.responses import JSONResponse

class BodyLimit:
    def __init__(self, app, max_bytes=6*1024*1024):
        self.app=app
        self.max_bytes=max_bytes

    async def __call__(self, scope, receive, send):
        if scope["type"]!="http" or scope.get("method") not in ("POST","PUT","PATCH"):
            return await self.app(scope,receive,send)
        headers=dict(scope.get("headers",[]))
        try:
            length=int(headers.get(b"content-length",b"0"))
            if length<0 or length>self.max_bytes:
                return await JSONResponse({"detail":{"code":"BODY_TOO_LARGE"}},status_code=413)(scope,receive,send)
        except ValueError:
            return await JSONResponse({"detail":{"code":"INVALID_LENGTH"}},status_code=400)(scope,receive,send)
        data=bytearray()
        try:
            async with asyncio.timeout(30):
                while True:
                    event=await receive()
                    if event["type"]=="http.disconnect":
                        return
                    chunk=event.get("body",b"")
                    if len(data)+len(chunk)>self.max_bytes:
                        return await JSONResponse({"detail":{"code":"BODY_TOO_LARGE"}},status_code=413)(scope,receive,send)
                    data.extend(chunk)
                    if not event.get("more_body",False):
                        break
        except TimeoutError:
            return await JSONResponse({"detail":{"code":"BODY_TIMEOUT"}},status_code=408)(scope,receive,send)
        body=bytes(data)
        del data
        sent=False
        async def replay():
            nonlocal sent
            if not sent:
                sent=True
                return {"type":"http.request","body":body,"more_body":False}
            return await receive()
        return await self.app(scope,replay,send)
