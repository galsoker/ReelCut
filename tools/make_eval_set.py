#!/usr/bin/env python3
"""Builds the Hebrew evaluation set for CI (word times: Edge boundaries refined on the clean signal).

1. Neural TTS (Microsoft Edge voices he-IL-AvriNeural / he-IL-HilaNeural via edge-tts) with the engine's own
   word-boundary times as ground truth: male, female, fast, slow, English inside Hebrew, numbers, repeated words,
   pauses, background music, background noise, two speakers, a long recording.
2. Real human speech: Google FLEURS Hebrew test utterances (text only ground truth, for WER).
3. Expected BPE ids of every reference text (HF tokenizers) to check the app's own tokenizer.

Usage: make_eval_set.py OUT_DIR TOKENIZER_JSON
"""
import asyncio, io, json, os, subprocess, sys
import numpy as np

OUT, TOK = sys.argv[1], sys.argv[2]
os.makedirs(OUT, exist_ok=True)
SR = 16000
manifest = []

def to_pcm(data: bytes) -> np.ndarray:
    raw = subprocess.run(["ffmpeg", "-loglevel", "error", "-i", "-", "-ar", str(SR), "-ac", "1", "-f", "f32le", "-"],
                         input=data, capture_output=True, check=True).stdout
    return np.frombuffer(raw, dtype=np.float32).copy()

async def tts(text, voice, rate="+0%"):
    import edge_tts
    try:
        com = edge_tts.Communicate(text, voice, rate=rate, boundary="WordBoundary")
    except TypeError:
        com = edge_tts.Communicate(text, voice, rate=rate)
    audio, words = bytearray(), []
    async for ch in com.stream():
        if ch["type"] == "audio": audio += ch["data"]
        elif ch["type"] == "WordBoundary":
            s = ch["offset"] / 10_000; e = (ch["offset"] + ch["duration"]) / 10_000
            words.append([ch["text"], int(s), int(e)])
    pcm = to_pcm(bytes(audio))
    return pcm, refine(pcm, words)

def refine(pcm, words):
    """Edge's word boundaries tile (a word "starts" where the pause before it starts).
    On the clean synthetic signal, silence is near-digital, so move each start to the first 5 ms window with sound
    and each end to the last one (threshold -50 dBFS) inside the word's own span."""
    win = SR // 200
    n = len(pcm) // win
    db = 20 * np.log10(np.sqrt(np.mean(pcm[: n * win].reshape(n, win) ** 2, axis=1)) + 1e-9)
    loud = db > -50
    out = []
    for w, s, e in words:
        a, b = int(s / 5), min(int(e / 5), n)
        idx = np.nonzero(loud[a:b])[0]
        if len(idx): out.append([w, int(a + idx[0]) * 5, int(a + idx[-1] + 1) * 5])
        else: out.append([w, s, e])
    return out

def save(name, cat, pcm, ref, words=None):
    path = os.path.join(OUT, name + ".f32")
    pcm.astype(np.float32).tofile(path)
    item = {"name": name, "category": cat, "audio": os.path.abspath(path), "ref": ref}
    if words: item["words"] = [{"w": w, "s": s, "e": e} for w, s, e in words]
    manifest.append(item)
    print(f"{name:14s} {cat:22s} {len(pcm)/SR:5.1f}s words={len(words) if words else '-'}")

def music(n):
    t = np.arange(n) / SR
    chord = sum(np.sin(2 * np.pi * f * t) for f in (220, 277.2, 329.6, 440))
    beat = (np.sin(2 * np.pi * 2 * t) > 0.6).astype(np.float32) * np.sin(2 * np.pi * 60 * t)
    return (0.05 * chord / 4 + 0.08 * beat).astype(np.float32)

def pink(n, seed=1):
    rng = np.random.default_rng(seed)
    w = rng.standard_normal(n)
    b = np.cumsum(w); b -= np.convolve(b, np.ones(400) / 400, mode="same")
    return (b / (np.abs(b).max() + 1e-9)).astype(np.float32)

def mix_snr(speech, noise, snr_db):
    ps = np.mean(speech ** 2) + 1e-12; pn = np.mean(noise ** 2) + 1e-12
    return speech + noise * np.sqrt(ps / (pn * 10 ** (snr_db / 10)))

def pad(pcm, words, lead_ms):
    lead = np.zeros(int(lead_ms * SR / 1000), dtype=np.float32)
    return np.concatenate([lead, pcm]), [[w, s + lead_ms, e + lead_ms] for w, s, e in words]

S = {
    "intro": "שלום לכולם, היום אני רוצה להראות לכם את המוצר החדש שלנו.",
    "shop": "החנות שלנו פתוחה מיום ראשון עד חמישי, ויש משלוח חינם לכל הארץ.",
    "tip": "הטיפ הכי חשוב שאני יכולה לתת לכם הוא להתחיל לצלם כבר היום.",
    "eng": "אני עורך את הסרטונים ב-iPhone ומעלה אותם ל-TikTok ול-Instagram.",
    "num": "בשנת 2024 מכרנו יותר מ-350 יחידות, והמחיר עכשיו רק 199 שקלים.",
    "rep": "כן כן, זה באמת באמת עובד, אני אני בעצמי ניסיתי את זה.",
    "cta": "תלחצו על הקישור, תירשמו עכשיו, ותקבלו עשרים אחוז הנחה.",
    "story": "לפני שנה פתחתי עסק קטן מהבית, ולא האמנתי כמה אנשים יתעניינו.",
}

async def build_tts():
    M, F = "he-IL-AvriNeural", "he-IL-HilaNeural"
    pcm, w = await tts(S["intro"], M); p2, w2 = pad(pcm, w, 300); save("male", "גבר, קצב רגיל", p2, S["intro"], w2)
    pcm, w = await tts(S["tip"], F); p2, w2 = pad(pcm, w, 300); save("female", "אישה, קצב רגיל", p2, S["tip"], w2)
    pcm, w = await tts(S["shop"], M, "+40%"); p2, w2 = pad(pcm, w, 300); save("fast", "דיבור מהיר", p2, S["shop"], w2)
    pcm, w = await tts(S["story"], F, "-30%"); p2, w2 = pad(pcm, w, 300); save("slow", "דיבור איטי", p2, S["story"], w2)
    pcm, w = await tts(S["eng"], M); p2, w2 = pad(pcm, w, 300); save("english", "עברית עם אנגלית", p2, S["eng"], w2)
    pcm, w = await tts(S["num"], F); p2, w2 = pad(pcm, w, 300); save("numbers", "מספרים", p2, S["num"], w2)
    pcm, w = await tts(S["rep"], M); p2, w2 = pad(pcm, w, 300); save("repeat", "מילים חוזרות", p2, S["rep"], w2)
    pcm, w = await tts(S["cta"], F); p2, w2 = pad(pcm, w, 300); save("music", "מוזיקת רקע", mix_snr(p2, music(len(p2)), 8), S["cta"], w2)
    pcm, w = await tts(S["intro"], F); p2, w2 = pad(pcm, w, 300); save("noise", "רעש רקע (SNR 10dB)", mix_snr(p2, pink(len(p2)), 10), S["intro"], w2)
    # pauses + two speakers: sentences with silences between them, alternating voices
    parts, words, t, ref = [np.zeros(int(0.4 * SR), np.float32)], [], 400, []
    for i, (key, voice) in enumerate([("intro", M), ("tip", F), ("cta", M)]):
        pcm, w = await tts(S[key], voice)
        words += [[a, b + t, c + t] for a, b, c in w]; ref.append(S[key])
        parts.append(pcm); t += len(pcm) * 1000 // SR
        gap = [700, 1500, 400][i]; parts.append(np.zeros(int(gap * SR / 1000), np.float32)); t += gap
    save("dialog", "שני דוברים + הפסקות", np.concatenate(parts), " ".join(ref), words)
    # long: all sentences, ~60 s
    parts, words, t, ref = [np.zeros(int(0.3 * SR), np.float32)], [], 300, []
    for i, key in enumerate(list(S) * 2):
        voice = M if i % 2 == 0 else F
        pcm, w = await tts(S[key], voice, "+10%" if i % 3 == 0 else "+0%")
        words += [[a, b + t, c + t] for a, b, c in w]; ref.append(S[key])
        parts.append(pcm); t += len(pcm) * 1000 // SR
        parts.append(np.zeros(int(0.35 * SR), np.float32)); t += 350
    save("long", "הקלטה ארוכה", np.concatenate(parts), " ".join(ref), words)

try:
    asyncio.run(build_tts())
except Exception as e:
    print("TTS SET FAILED:", type(e).__name__, e)

# ---- real speech: FLEURS Hebrew (test split), first utterances of the parquet conversion
try:
    from huggingface_hub import hf_hub_download
    import pyarrow.parquet as pq
    path = hf_hub_download("google/fleurs", "he_il/test/0000.parquet", repo_type="dataset", revision="refs/convert/parquet")
    tbl = pq.read_table(path).to_pylist()
    n = 0
    for row in tbl:
        if n >= int(os.environ.get("FLEURS_N", "24")): break
        audio = row["audio"]; data = audio.get("bytes")
        if not data: continue
        text = row.get("raw_transcription") or row.get("transcription")
        save(f"fleurs{n:02d}", "דיבור אמיתי (FLEURS)", to_pcm(data), text)
        n += 1
except Exception as e:
    print("FLEURS FAILED:", type(e).__name__, str(e)[:300])

# ---- expected BPE ids
try:
    from tokenizers import Tokenizer
    tok = Tokenizer.from_file(TOK)
    for item in manifest:
        item["bpe"] = tok.encode(item["ref"], add_special_tokens=False).ids
except Exception as e:
    print("BPE REFERENCE FAILED:", e)

json.dump(manifest, open(os.path.join(OUT, "manifest.json"), "w"), ensure_ascii=False, indent=1)
print("samples:", len(manifest))
