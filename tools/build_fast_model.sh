#!/usr/bin/env bash
# Builds the built-in FAST Hebrew speech model: Ozen-v1 (60.7M params, Apache-2.0, distilled from
# ivrit.ai Whisper large-v3-turbo). Its ONNX encoder/decoder are quantized to int8 (~60 MB total) and
# verified against the original PyTorch model on synthetic Hebrew speech.
# Output folder: ozen/ (encoder.int8.onnx, decoder.int8.onnx, tokenizer.json, generation_config.json, config.json)
set -euo pipefail
OUT="$(realpath -m "${1:-model-out}")/ozen"
mkdir -p "$OUT" work && cd work

python3 -m pip install --quiet --upgrade pip
python3 -m pip install --quiet torch --index-url https://download.pytorch.org/whl/cpu
python3 -m pip install --quiet "transformers>=4.44" safetensors huggingface_hub numpy onnx onnxruntime

python3 - "$OUT" <<'PY'
import sys, os, json, shutil
from huggingface_hub import snapshot_download
from onnxruntime.quantization import quantize_dynamic, QuantType
import onnxruntime as ort
out = sys.argv[1]
d = snapshot_download("itayinbar/Ozen-v1", local_dir="ozen-src")
for f in ["tokenizer.json", "generation_config.json", "config.json", "preprocessor_config.json", "tokenizer_config.json", "special_tokens_map.json"]:
    if os.path.exists(f"{d}/{f}"): shutil.copy(f"{d}/{f}", out)
# Only MatMul/Gemm (99% of the weights): ConvInteger is missing in ONNX Runtime Mobile/Java builds.
quantize_dynamic(f"{d}/onnx/encoder_model.onnx", f"{out}/encoder.int8.onnx", weight_type=QuantType.QInt8, per_channel=True, op_types_to_quantize=["MatMul", "Gemm"])
quantize_dynamic(f"{d}/onnx/decoder_model_merged.onnx", f"{out}/decoder.int8.onnx", weight_type=QuantType.QInt8, per_channel=True, op_types_to_quantize=["MatMul", "Gemm"], extra_options={"EnableSubgraph": True})
for n in ["encoder.int8.onnx", "decoder.int8.onnx"]:
    s = ort.InferenceSession(f"{out}/{n}")
    print(f"== {n} ({os.path.getsize(f'{out}/{n}')//1_000_000} MB)")
    for i in s.get_inputs()[:6] + s.get_inputs()[-2:]: print("  in ", i.name, i.shape, i.type)
    for o in s.get_outputs()[:4]: print("  out", o.name, o.shape, o.type)
print("generation_config:", json.dumps(json.load(open(f"{d}/generation_config.json"))))
tok = json.load(open(f"{d}/tokenizer.json"))
print("tokenizer model:", tok["model"]["type"], "decoder:", json.dumps(tok.get("decoder"))[:200], "pre:", json.dumps(tok.get("pre_tokenizer"))[:120])
print("added tokens:", [(t["id"], t["content"]) for t in tok["added_tokens"]][:40])
PY

# ---- verification on synthetic Hebrew speech: original PyTorch model vs our int8 ONNX greedy loop
if command -v espeak-ng >/dev/null && command -v ffmpeg >/dev/null; then
  espeak-ng -v he -s 130 -w he.wav "שלום לכולם, היום אני אראה לכם את החנות החדשה שלנו" && \
  ffmpeg -loglevel error -y -i he.wav -ar 16000 -ac 1 -f f32le he16.f32 && \
  python3 - "$OUT" <<'PY'
import sys, numpy as np, json, time, torch, onnxruntime as ort
from transformers import AutoModelForSpeechSeq2Seq, AutoProcessor
out = sys.argv[1]
audio = np.fromfile("he16.f32", dtype=np.float32)
proc = AutoProcessor.from_pretrained("ozen-src")
model = AutoModelForSpeechSeq2Seq.from_pretrained("ozen-src")
feats = proc(audio, sampling_rate=16000, return_tensors="pt").input_features
from transformers import GenerationMixin
g0 = json.load(open(f"{out}/generation_config.json"))
# The model card says: plain generate, no language/task tokens (not Whisper's own generate()).
ids = GenerationMixin.generate(model, input_features=feats, max_new_tokens=200,
                               decoder_start_token_id=g0.get("decoder_start_token_id", 1), eos_token_id=g0.get("eos_token_id", 2))
print("REFERENCE (PyTorch):", proc.batch_decode(ids, skip_special_tokens=True)[0])
print("REFERENCE ids:", ids[0].tolist()[:12])
np.save("feats.npy", feats.numpy())
gen = json.load(open(f"{out}/generation_config.json"))
enc = ort.InferenceSession(f"{out}/encoder.int8.onnx"); dec = ort.InferenceSession(f"{out}/decoder.int8.onnx")
t = time.time()
hs = enc.run(None, {enc.get_inputs()[0].name: feats.numpy()})[0]
print("encoder", hs.shape, f"{time.time()-t:.2f}s")
names = [i.name for i in dec.get_inputs()]
special = {t["id"] for t in json.load(open(f"{out}/tokenizer.json"))["added_tokens"] if t.get("special")}
ref = ids[0].tolist()
start = []
for v in ref:
    if v in special and v != gen.get("eos_token_id"): start.append(v)
    else: break
print("prompt tokens:", start)
feed_ids = np.array([start], dtype=np.int64)
past = {}
for i in dec.get_inputs():
    if i.name.startswith("past_key_values"):
        heads, dim = i.shape[1], i.shape[3]
        past[i.name] = np.zeros((1, heads, 0, dim), dtype=np.float32)
outs_names = [o.name for o in dec.get_outputs()]
tokens = list(start); enc_kv = {}
for step in range(200):
    feed = {"input_ids": feed_ids, "encoder_hidden_states": hs, "use_cache_branch": np.array([step > 0])}
    for n, v in past.items():
        feed[n] = enc_kv.get(n, v) if ".encoder." in n and step > 0 else v
    res = dict(zip(outs_names, dec.run(None, {k: v for k, v in feed.items() if k in names})))
    lg = res["logits"][0, -1]
    if step < 4: print(f"PYTHON step {step} top5:", ", ".join(f"{i}:{lg[i]:.3f}" for i in lg.argsort()[::-1][:5]))
    nxt = int(lg.argmax())
    for n in list(past):
        p = n.replace("past_key_values", "present")
        if ".encoder." in n:
            if step == 0: enc_kv[n] = res[p]
        else: past[n] = res[p]
    if nxt == gen.get("eos_token_id"): break
    tokens.append(nxt); feed_ids = np.array([[nxt]], dtype=np.int64)
print("ONNX int8 greedy:", proc.tokenizer.decode(tokens, skip_special_tokens=True), f"({time.time()-t:.2f}s)")
print("ONNX ids:", tokens[:12], "onnxruntime", ort.__version__)
PY
fi
cp he16.f32 "$OUT/../he16.f32" 2>/dev/null || true
ls -la "$OUT"
