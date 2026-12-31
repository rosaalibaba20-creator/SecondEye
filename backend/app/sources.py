"""Curated manufacturer directory. No scraping or model-generated links."""
from urllib.parse import urlsplit

PORTALS = (
    {"brand":"Bosch","region":"US","url":"https://www.bosch-home.com/us/owner-support/owner-manuals/","kind":"manufacturer_portal","checked_on":"2027-01-01"},
    {"brand":"LG","region":"US","url":"https://www.lg.com/us/support","kind":"manufacturer_portal","checked_on":"2027-01-01"},
    {"brand":"Samsung","region":"US","url":"https://www.samsung.com/us/support/downloads/","kind":"manufacturer_portal","checked_on":"2027-01-01"},
)
# Populate only after human review of exact model, region, URL and document version.
MANUALS = ()

def safe_url(url,brand):
    try:
        u=urlsplit(url)
        hosts={p["brand"].casefold():urlsplit(p["url"]).hostname for p in PORTALS}
        return bool(u.scheme=="https" and u.hostname==hosts.get(brand.casefold()) and u.hostname and not u.username and not u.password and u.port in (None,443))
    except (ValueError,TypeError,AttributeError):
        return False

def lookup(brand="",model="",region="US"):
    b,m,r=brand.strip().casefold(),model.strip().casefold(),region.strip().upper()
    portals=[p for p in PORTALS if p["region"]==r and (not b or p["brand"].casefold()==b) and safe_url(p["url"],p["brand"])]
    matches=[p for p in MANUALS if b and m and p.get("reviewed") is True and p["brand"].casefold()==b and p["model"].casefold()==m and p["region"]==r and safe_url(p["url"],p["brand"])]
    return {"portals":portals,"manuals":matches,"status":"exact_model_match" if matches else "no_verified_manual","model_confirmed":False}
