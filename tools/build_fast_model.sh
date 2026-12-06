#!/usr/bin/env bash
# Builds the built-in FAST Hebrew speech model for the app:
#   Ozen-v1 (60.7M params, Apache-2.0, distilled from ivrit.ai Whisper large-v3-turbo)
#   -> whisper.cpp ggml -> q8_0 (~65 MB).
# Runs in CI (GitHub Actions) and works on any Linux/macOS machine with Python 3 + CMake.
set -euo pipefail
OUT="${1:-model-out}"
mkdir -p "$OUT" work && cd work

python3 -m pip install --quiet --upgrade pip
python3 -m pip install --quiet torch --index-url https://download.pytorch.org/whl/cpu
python3 -m pip install --quiet "transformers>=4.44" safetensors huggingface_hub numpy

[ -d wcpp ] || git clone --quiet --depth 1 --branch v1.7.6 https://github.com/ggml-org/whisper.cpp wcpp
[ -d openai-whisper ] || git clone --quiet --depth 1 https://github.com/openai/whisper openai-whisper

python3 - <<'PY'
import os, json
from huggingface_hub import snapshot_download, hf_hub_download
snapshot_download("itayinbar/Ozen-v1", local_dir="ozen",
                  allow_patterns=["*.json", "*.safetensors", "*.txt", "*.bin"], ignore_patterns=["onnx/*"])
# Tokenizer files whisper.cpp's converter needs; Ozen uses the standard multilingual Whisper vocabulary.
for f in ["vocab.json", "added_tokens.json", "merges.txt", "normalizer.json"]:
    if not os.path.exists(f"ozen/{f}"):
        hf_hub_download("openai/whisper-base", f, local_dir="ozen")
cfg = json.load(open("ozen/config.json"))
print("Ozen config:", {k: cfg.get(k) for k in ["d_model", "encoder_layers", "decoder_layers", "num_mel_bins", "vocab_size"]})
PY

python3 wcpp/models/convert-h5-to-ggml.py ozen openai-whisper .
cmake -S wcpp -B wbuild -DCMAKE_BUILD_TYPE=Release -DWHISPER_BUILD_EXAMPLES=ON > /dev/null
cmake --build wbuild -j 4 --config Release --target whisper-cli quantize > /dev/null
./wbuild/bin/quantize ggml-model.bin "../$OUT/ggml-ozen-v1-q8_0.bin" q8_0
ls -la "../$OUT"

# ---- smoke test: synthetic Hebrew speech must come back as Hebrew text
if command -v espeak-ng >/dev/null && command -v ffmpeg >/dev/null; then
  espeak-ng -v he -s 130 -w he.wav "שלום לכולם, היום אני אראה לכם את החנות החדשה שלנו" || true
  if [ -f he.wav ]; then
    ffmpeg -loglevel error -y -i he.wav -ar 16000 -ac 1 he16.wav
    echo "=== SMOKE TEST (expect Hebrew) ==="
    /usr/bin/time -v ./wbuild/bin/whisper-cli -m "../$OUT/ggml-ozen-v1-q8_0.bin" -f he16.wav -l he -t 4 -nt 2>&1 | grep -vE "^whisper_|^ggml_|^system_info|^main:|^\s*$" | head -20 || true
  fi
fi
