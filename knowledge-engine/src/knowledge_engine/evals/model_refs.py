"""CLI model references `preset:model` → ProviderSpec. Keys come from environment variables, never from arguments."""

import os
from dataclasses import dataclass

from knowledge_engine.schemas import ProviderSpec, ProviderType


@dataclass(slots=True, frozen=True)
class Preset:
    type: ProviderType
    base_url: str | None
    key_env: str | None
    base_url_env: str | None = None


# Đồng bộ (tối thiểu) với platform-api/src/main/resources/provider-catalog.json.
PRESETS: dict[str, Preset] = {
    "mock": Preset(ProviderType.MOCK, None, None),
    "openai": Preset(ProviderType.OPENAI_COMPATIBLE, "https://api.openai.com/v1", "OPENAI_API_KEY"),
    "anthropic": Preset(ProviderType.ANTHROPIC, "https://api.anthropic.com", "ANTHROPIC_API_KEY"),
    "deepseek": Preset(ProviderType.OPENAI_COMPATIBLE, "https://api.deepseek.com/v1", "DEEPSEEK_API_KEY"),
    "gemini": Preset(
        ProviderType.OPENAI_COMPATIBLE, "https://generativelanguage.googleapis.com/v1beta/openai", "GEMINI_API_KEY"
    ),
    "groq": Preset(ProviderType.OPENAI_COMPATIBLE, "https://api.groq.com/openai/v1", "GROQ_API_KEY"),
    "openrouter": Preset(ProviderType.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1", "OPENROUTER_API_KEY"),
    "mistral": Preset(ProviderType.OPENAI_COMPATIBLE, "https://api.mistral.ai/v1", "MISTRAL_API_KEY"),
    "jina": Preset(ProviderType.OPENAI_COMPATIBLE, "https://api.jina.ai/v1", "JINA_API_KEY"),
    "cohere": Preset(ProviderType.OPENAI_COMPATIBLE, "https://api.cohere.com/v2", "COHERE_API_KEY"),
    "ollama": Preset(ProviderType.OPENAI_COMPATIBLE, "http://localhost:11434/v1", None, "OLLAMA_BASE_URL"),
    "custom": Preset(ProviderType.OPENAI_COMPATIBLE, None, "CUSTOM_API_KEY", "CUSTOM_BASE_URL"),
}


class ModelRefError(ValueError):
    pass


@dataclass(slots=True, frozen=True)
class ModelRef:
    preset: str
    model: str
    provider: ProviderSpec

    def describe(self) -> str:
        return f"{self.preset}:{self.model}"


def parse_model_ref(value: str, env: dict[str, str] | None = None) -> ModelRef:
    """`openai:gpt-5.4-mini`, `ollama:qwen3:8b` (split on the FIRST colon), `mock:mock`."""

    environ = os.environ if env is None else env
    preset_name, sep, model = value.partition(":")
    preset_name = preset_name.strip().lower()
    model = model.strip()
    if not sep or not model:
        raise ModelRefError(f"'{value}': cần dạng preset:model (vd. openai:gpt-5.4-mini)")
    preset = PRESETS.get(preset_name)
    if preset is None:
        raise ModelRefError(f"'{value}': preset không hỗ trợ; chọn một trong {', '.join(sorted(PRESETS))}")

    base_url = (environ.get(preset.base_url_env) if preset.base_url_env else None) or preset.base_url
    if preset.type is not ProviderType.MOCK and not base_url:
        raise ModelRefError(f"'{value}': thiếu base URL — đặt biến môi trường {preset.base_url_env}")
    api_key = environ.get(preset.key_env) if preset.key_env else None
    if preset.key_env and not api_key and preset_name != "custom":
        raise ModelRefError(f"'{value}': thiếu API key — đặt biến môi trường {preset.key_env}")
    provider = ProviderSpec(type=preset.type, base_url=base_url, api_key=api_key or None)
    return ModelRef(preset_name, model, provider)
