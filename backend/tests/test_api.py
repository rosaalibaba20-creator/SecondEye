from io import BytesIO
from uuid import uuid4
from PIL import Image
from fastapi.testclient import TestClient
from app.main import app, MAX_BYTES

client = TestClient(app)

def jpeg(color='red'):
    f = BytesIO(); Image.new('RGB', (32, 32), color).save(f, 'JPEG'); return f.getvalue()

def setup():
    token = client.post('/api/v1/auth/guest').json()['access_token']
    h = {'Authorization': f'Bearer {token}'}
    sid = client.post('/api/v1/sessions', headers=h).json()['session_id']
    return h, sid

def submit(h, sid, data=None, key=None, mime='image/jpeg', locale='fa-IR'):
    return client.post('/api/v1/analyses', headers={**h, 'Idempotency-Key': str(key or uuid4())},
        data={'session_id':sid,'locale':locale,'intent':'identify'},
        files={'image':('a.jpg', jpeg() if data is None else data, mime)})

def test_health():
    assert client.get('/api/v1/health').json()['provider'] == 'mock'

def test_flow():
    h,s=setup(); r=submit(h,s); assert r.status_code==202
    out=client.get('/api/v1/analyses/'+r.json()['analysis_id'],headers=h).json()
    assert out['status']=='completed' and out['result']['is_mock']
    assert out['result']['device']['model'] is None and out['result']['safety']['block_guide']

def test_english():
    h,s=setup(); r=submit(h,s,locale='en-US'); assert r.status_code==202
    assert client.get('/api/v1/analyses/'+r.json()['analysis_id'],headers=h).json()['result']['device']['display_name']=='Unknown device'

def test_unauthorized():
    assert client.post('/api/v1/sessions').status_code==401

def test_other_owner():
    h,s=setup(); h2,_=setup(); r=submit(h,s)
    assert submit(h2,s).status_code==404
    assert client.get('/api/v1/analyses/'+r.json()['analysis_id'],headers=h2).status_code==404

def test_idempotent():
    h,s=setup(); k=uuid4(); a=submit(h,s,key=k); b=submit(h,s,key=k)
    assert a.json()==b.json()
    assert submit(h,s,key=k,data=jpeg('blue')).status_code==409

def test_invalid_image():
    h,s=setup(); assert submit(h,s,data=b'not jpeg').status_code==422

def test_mime():
    h,s=setup(); assert submit(h,s,mime='image/png').status_code==415

def test_large():
    h,s=setup(); assert submit(h,s,data=b'x'*(MAX_BYTES+1)).status_code==413

def test_bad_locale():
    h,s=setup(); assert submit(h,s,locale='xx').status_code==422
