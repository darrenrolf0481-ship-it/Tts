"""FastAPI REST API wrapper for Rhasspy Piper neural text-to-speech.

Exposes POST /api/tts (and POST /synthesize) to synthesize text into 16-bit WAV audio
using local Piper .onnx voice models, plus GET /api/voices and GET /health.
"""

from __future__ import annotations

import io
import os
import re
import threading
import time
import wave
from pathlib import Path
from typing import Dict, List, Optional

from fastapi import FastAPI, HTTPException, Response
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel, Field

try:
    from piper.voice import PiperVoice
except ImportError:  # pragma: no cover - surfaced clearly at synthesis time
    PiperVoice = None  # type: ignore[assignment]

try:
    from piper.config import SynthesisConfig
except ImportError:
    SynthesisConfig = None  # type: ignore[assignment]


MODELS_DIR = Path(os.getenv("PIPER_MODELS_DIR", "./models")).resolve()
DEFAULT_VOICE = os.getenv("PIPER_DEFAULT_VOICE", "en_US-lessac-medium")
USE_CUDA = os.getenv("PIPER_USE_CUDA", "false").lower() == "true"

SAFE_VOICE_KEY_RE = re.compile(r"^[A-Za-z0-9._-]+$")

app = FastAPI(
    title="Piper TTS REST API",
    description="Fast, local neural text-to-speech REST API wrapper for rhasspy/piper.",
    version="1.0.0",
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=os.getenv("PIPER_CORS_ORIGINS", "*").split(","),
    allow_credentials=False,
    allow_methods=["GET", "POST", "OPTIONS"],
    allow_headers=["*"],
)


class SynthesizeRequest(BaseModel):
    text: str = Field(..., min_length=1, max_length=5000, description="Text to synthesize into speech.")
    voice: Optional[str] = Field(
        default=None,
        max_length=128,
        description="Voice model key (filename stem without .onnx). Uses PIPER_DEFAULT_VOICE when omitted.",
    )
    speaker_id: Optional[int] = Field(
        default=None,
        ge=0,
        le=10000,
        description="Optional speaker ID for multi-speaker Piper models.",
    )
    length_scale: float = Field(
        default=1.0,
        ge=0.25,
        le=3.0,
        description="Speaking speed multiplier (< 1.0 faster, > 1.0 slower).",
    )
    noise_scale: float = Field(
        default=0.667,
        ge=0.0,
        le=1.5,
        description="Generator noise controlling vocal expressiveness.",
    )
    noise_w: float = Field(
        default=0.8,
        ge=0.0,
        le=1.5,
        description="Phoneme duration width noise.",
    )
    sentence_silence: float = Field(
        default=0.2,
        ge=0.0,
        le=3.0,
        description="Seconds of silence inserted between sentences.",
    )


class VoiceInfo(BaseModel):
    voice_key: str
    onnx_file: str
    config_file: str
    size_bytes: int


class PiperVoiceCache:
    """Thread-safe cache of loaded PiperVoice ONNX sessions."""

    def __init__(self, models_dir: Path, use_cuda: bool = False) -> None:
        self._models_dir = models_dir
        self._use_cuda = use_cuda
        self._lock = threading.Lock()
        self._cache: Dict[str, object] = {}

    def list_voices(self) -> List[VoiceInfo]:
        if not self._models_dir.exists():
            return []
        results: List[VoiceInfo] = []
        for onnx_path in sorted(self._models_dir.glob("*.onnx")):
            config_path = Path(f"{onnx_path}.json")
            if not config_path.exists():
                continue
            results.append(
                VoiceInfo(
                    voice_key=onnx_path.stem,
                    onnx_file=onnx_path.name,
                    config_file=config_path.name,
                    size_bytes=onnx_path.stat().st_size,
                )
            )
        return results

    def get_voice(self, voice_key: str):
        if PiperVoice is None:
            raise HTTPException(
                status_code=503,
                detail="piper-tts is not installed. Run: pip install -r requirements.txt",
            )
        if not SAFE_VOICE_KEY_RE.match(voice_key):
            raise HTTPException(status_code=400, detail="Invalid voice key format.")

        onnx_path = (self._models_dir / f"{voice_key}.onnx").resolve()
        config_path = (self._models_dir / f"{voice_key}.onnx.json").resolve()

        # Prevent path traversal outside PIPER_MODELS_DIR
        if self._models_dir not in onnx_path.parents or self._models_dir not in config_path.parents:
            raise HTTPException(status_code=400, detail="Invalid voice path.")
        if not onnx_path.is_file() or not config_path.is_file():
            raise HTTPException(
                status_code=404,
                detail=f"Piper voice '{voice_key}' not found in {self._models_dir}.",
            )

        with self._lock:
            cached = self._cache.get(voice_key)
            if cached is not None:
                return cached
            loaded = PiperVoice.load(
                str(onnx_path),
                config_path=str(config_path),
                use_cuda=self._use_cuda,
            )
            self._cache[voice_key] = loaded
            return loaded


voice_cache = PiperVoiceCache(MODELS_DIR, use_cuda=USE_CUDA)


@app.get("/health")
def health_check() -> dict:
    voices = voice_cache.list_voices()
    return {
        "status": "ok",
        "engine": "piper",
        "models_dir": str(MODELS_DIR),
        "default_voice": DEFAULT_VOICE,
        "installed_voices": len(voices),
    }


@app.get("/api/voices", response_model=List[VoiceInfo])
def list_voices() -> List[VoiceInfo]:
    return voice_cache.list_voices()


@app.post(
    "/api/tts",
    responses={
        200: {
            "content": {"audio/wav": {}},
            "description": "Synthesized 16-bit mono PCM WAV audio.",
        }
    },
)
@app.post("/synthesize", include_in_schema=False)
def synthesize_speech(payload: SynthesizeRequest) -> Response:
    voice_key = (payload.voice or DEFAULT_VOICE).strip()
    voice = voice_cache.get_voice(voice_key)

    start_time = time.perf_counter()
    wav_buffer = io.BytesIO()
    with wave.open(wav_buffer, "wb") as wav_file:
        text = payload.text.strip()
        if hasattr(voice, "synthesize_wav"):
            if SynthesisConfig is not None:
                syn_config = SynthesisConfig(
                    speaker_id=payload.speaker_id,
                    length_scale=payload.length_scale,
                    noise_scale=payload.noise_scale,
                    noise_w_scale=payload.noise_w,
                )
                voice.synthesize_wav(text, wav_file, syn_config=syn_config)
            else:
                voice.synthesize_wav(text, wav_file)
        else:
            voice.synthesize(
                text,
                wav_file,
                speaker_id=payload.speaker_id,
                length_scale=payload.length_scale,
                noise_scale=payload.noise_scale,
                noise_w=payload.noise_w,
                sentence_silence=payload.sentence_silence,
            )

    elapsed_ms = int((time.perf_counter() - start_time) * 1000)
    wav_bytes = wav_buffer.getvalue()
    sample_rate = getattr(getattr(voice, "config", None), "sample_rate", 22050)
    pcm_bytes = max(0, len(wav_bytes) - 44)
    duration_ms = int((pcm_bytes / 2) * 1000 / max(1, sample_rate))

    safe_filename = f"{voice_key}.wav"
    return Response(
        content=wav_bytes,
        media_type="audio/wav",
        headers={
            "Content-Disposition": f'attachment; filename="{safe_filename}"',
            "X-Piper-Voice": voice_key,
            "X-Synthesis-Ms": str(elapsed_ms),
            "X-Audio-Duration-Ms": str(duration_ms),
            "X-Sample-Rate": str(sample_rate),
        },
    )
