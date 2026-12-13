# Piper TTS FastAPI Wrapper

A lightweight FastAPI REST API wrapper around [rhasspy/piper](https://github.com/rhasspy/piper) that accepts text via `POST /api/tts` and returns synthesized 16-bit WAV audio.

## Setup

```bash
cd piper-api
python -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
```

Download a Piper voice `.onnx` and `.onnx.json` pair into `./models` (e.g. `en_US-lessac-medium.onnx` and `en_US-lessac-medium.onnx.json` from `rhasspy/piper-voices` on Hugging Face), then start the server:

```bash
PIPER_MODELS_DIR=./models PIPER_DEFAULT_VOICE=en_US-lessac-medium \
  uvicorn main:app --host 0.0.0.0 --port 8000
```

## Example Request

```bash
curl -X POST http://localhost:8000/api/tts \
  -H "Content-Type: application/json" \
  -d '{
    "text": "Hello from the Piper FastAPI wrapper!",
    "voice": "en_US-lessac-medium",
    "length_scale": 1.0,
    "noise_scale": 0.667,
    "noise_w": 0.8,
    "sentence_silence": 0.2
  }' \
  --output speech.wav
```

## Endpoints

- `GET /health` — Server status, active models directory, and installed voice count.
- `GET /api/voices` — Lists all `.onnx` + `.onnx.json` voices discovered in `PIPER_MODELS_DIR`.
- `POST /api/tts` (alias: `POST /synthesize`) — Synthesizes JSON payload text and returns `audio/wav`.
