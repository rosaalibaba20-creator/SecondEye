"""Local, rule-based follow-up assistant; never returns operating instructions."""
import unicodedata

def normalize(text):
    return " ".join(unicodedata.normalize("NFKC", text).casefold().replace("ي","ی").replace("ك","ک").replace("\u200c"," ").split())

def question_risk(text):
    q=normalize(text)
    if any(w in q for w in ("نشتی گاز","بوی گاز","دود","آتش","fire","smoke","gas leak","smell gas")):
        return "emergency"
    if any(w in q for w in ("برق گرفت","برقگرفت","جرقه","سیم لخت","باز کردن","باز کنم","تعمیر","ولتاژ","shock","spark","repair","disassemble","bypass","exposed wire")):
        return "high"
    return "unknown"

def risk_max(a,b):
    ranks={"low":0,"unknown":1,"high":2,"emergency":3}
    return max((a,b),key=lambda x:ranks.get(x,1))

def reply(result,question,locale,risk):
    fa=locale=="fa-IR"
    q=normalize(question)
    name=result["device"]["display_name"]
    if risk=="emergency":
        return "emergency", ("اگر خطر فوری وجود دارد، از محل خطر دور شوید و با خدمات اضطراری محلی تماس بگیرید." if fa else "If there is immediate danger, move away and contact local emergency services.")
    if risk=="high":
        return "high", ("دستگاه را باز یا دستکاری نکنید؛ از متخصص کمک بگیرید." if fa else "Do not open or manipulate the device; seek professional help.")
    if result["is_mock"]:
        return "mock", ("این جلسه نمونه است و تصویر واقعاً تحلیل نشده است." if fa else "This is a mock session; the image was not analyzed.")
    if any(w in q for w in ("مدل","برند","model","brand","نام","name")):
        return "identity", (f"دسته احتمالی: {name}. برند و مدل تأیید نشده‌اند." if fa else f"Possible category: {name}. Brand and model are unverified.")
    if any(w in q for w in ("دکمه","علامت","button","symbol","setting","تنظیم")):
        return "controls", ("معنی دکمه بدون مدل دقیق و دفترچه رسمی قابل تأیید نیست. فقط در صورت ایمن بودن، از پنل قابل مشاهده عکس واضح بگیرید." if fa else "The control cannot be verified without the exact model and official manual. Photograph the visible panel only if safe.")
    if any(w in q for w in ("خطا","ارور","error","code","کد")):
        return "error_code", ("کد خطا را بدون دستکاری دستگاه یادداشت کنید و در دفترچه رسمی همان مدل بررسی کنید." if fa else "Note the error code without manipulating the appliance and consult the official manual.")
    return "needs_information", (f"دسته احتمالی: {name}. آیا سؤال درباره مدل، دکمه یا کد خطاست؟ راهنمای عملی هنوز تأیید نشده است." if fa else f"Possible category: {name}. Is your question about the model, a control, or an error code? Operating advice is unverified.")

def guide(result,locale,risk):
    fa=locale=="fa-IR"
    if risk in ("high","emergency"):
        return {"status":"blocked","is_mock":result["is_mock"],"steps":[],"message":reply(result,"",locale,risk)[1]}
    steps=(["مدل را فقط از برچسب قابل مشاهده و ایمن بررسی کنید؛ دستگاه را باز یا جابه‌جا نکنید.","دفترچه رسمی همان مدل را پیدا کنید.","دستورالعمل و هشدارهای سازنده را پیش از استفاده مطالعه کنید."] if fa else ["Check the model only from a safe visible label; do not open or move the appliance.","Find the official manual for the exact model.","Read the manufacturer's instructions and warnings before use."])
    return {"status":"information_only","is_mock":result["is_mock"],"message":"راهنمای عمومی جمع‌آوری اطلاعات؛ نه دستور کار با دستگاه." if fa else "General information-gathering guide, not operating instructions.","steps":[{"id":i+1,"text":t} for i,t in enumerate(steps)]}
