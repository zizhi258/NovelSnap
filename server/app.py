import copy
import io
import json
import os
import random
import re
import socket
import time
import urllib.parse
import urllib.request
import uuid
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from prompt_templates import (
    PHOTOREAL_ANCHOR,
    PHOTOREAL_ANCHOR_EN,
    build_llm_messages,
    get_template,
    list_templates,
)

try:
    from PIL import Image
except ImportError:
    Image = None

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
CONFIG_PATH = os.path.join(BASE_DIR, "config.json")
EXAMPLE_CONFIG_PATH = os.path.join(BASE_DIR, "config.example.json")


def load_config():
    path = CONFIG_PATH if os.path.isfile(CONFIG_PATH) else EXAMPLE_CONFIG_PATH
    with open(path, "r", encoding="utf-8") as f:
        cfg = json.load(f)
    return cfg


def resolve_path(rel_or_abs: str) -> str:
    if os.path.isabs(rel_or_abs):
        return rel_or_abs
    return os.path.normpath(os.path.join(BASE_DIR, rel_or_abs))


def replace_placeholders(obj, replacements):
    if isinstance(obj, dict):
        return {k: replace_placeholders(v, replacements) for k, v in obj.items()}
    if isinstance(obj, list):
        return [replace_placeholders(v, replacements) for v in obj]
    if isinstance(obj, str) and obj in replacements:
        return replacements[obj]
    return obj


def load_faces(cfg):
    preview_dir = cfg.get("preview_dir", "")
    manifest_path = os.path.join(preview_dir, "face_lora_manifest.json")
    if os.path.isfile(manifest_path):
        with open(manifest_path, "r", encoding="utf-8") as f:
            raw = json.load(f)
        out = []
        for item in raw:
            file_name = item.get("file", "")
            stem = os.path.splitext(file_name)[0]
            out.append({
                "file": file_name,
                "label": item.get("label", stem),
                "tags": item.get("tags", ""),
                "default_weight": 0.7,
                "preview_url": f"/api/preview/{urllib.parse.quote(stem + '.jpg')}",
            })
        return out

    # Fallback: scan *.jpg in preview_dir
    out = []
    if os.path.isdir(preview_dir):
        for fn in sorted(os.listdir(preview_dir)):
            if fn.lower().endswith((".jpg", ".jpeg", ".png", ".webp")):
                stem = os.path.splitext(fn)[0]
                out.append({
                    "file": f"{stem}.safetensors",
                    "label": stem,
                    "tags": "",
                    "default_weight": 0.7,
                    "preview_url": f"/api/preview/{urllib.parse.quote(fn)}",
                })
    return out


def _get_default_workflow_model(cfg) -> str:
    wf_map = cfg.get("workflows") or {}
    wf_rel = wf_map.get("detail") or wf_map.get("fast")
    if not wf_rel:
        return ""
    try:
        with open(resolve_path(wf_rel), "r", encoding="utf-8") as f:
            wf = json.load(f)
        for node in wf.values():
            if isinstance(node, dict) and node.get("class_type") == "UNETLoader":
                return str((node.get("inputs") or {}).get("unet_name") or "")
    except Exception:
        pass
    return ""


def _format_model_label(unet_name: str) -> str:
    base = os.path.basename(unet_name.replace("\\", "/"))
    stem = os.path.splitext(base)[0]
    for suffix in ("_int8_convrot", "-int8_convrot", "_int8", "_nvfp4", "-nvfp4"):
        stem = stem.replace(suffix, "")
    return stem


def load_models(cfg):
    """Fetch Krea 2 UNET base models live from ComfyUI /object_info/UNETLoader."""
    comfy_url = (cfg.get("comfyui_url") or "http://127.0.0.1:8188").rstrip("/")
    default_model = _get_default_workflow_model(cfg)
    raw_names = []
    try:
        with urllib.request.urlopen(f"{comfy_url}/object_info/UNETLoader", timeout=4) as r:
            info = json.loads(r.read().decode("utf-8"))
        spec = info.get("UNETLoader", {}).get("input", {}).get("required", {}).get("unet_name", [])
        if spec and isinstance(spec[0], list):
            raw_names = [str(x) for x in spec[0]]
    except Exception:
        pass

    krea_names = [n for n in raw_names if "krea2" in n.lower() and n.lower().endswith((".safetensors", ".gguf", ".ckpt"))]
    if default_model and default_model not in krea_names:
        krea_names.insert(0, default_model)
    elif default_model in krea_names:
        krea_names.remove(default_model)
        krea_names.insert(0, default_model)

    models = []
    for name in krea_names:
        norm_lower = name.lower()
        quant = "NVFP4" if "nvfp4" in norm_lower else ("INT8" if "int8" in norm_lower else "BF16/FP8")
        models.append({
            "id": name,
            "label": _format_model_label(name),
            "quant": quant,
            "is_default": name == default_model,
        })
    return models, default_model


REFUSAL_MARKERS = (
    "抱歉",
    "对不起",
    "我无法",
    "我不能",
    "无法生成",
    "不能生成",
    "无法按要求",
    "无法将这段",
    "未成年",
    "露骨性行为",
    "显式性器官",
    "作为人工智能",
    "作为一个AI",
    "I cannot",
    "I'm sorry",
    "I am sorry",
    "I can't",
)


def _extract_prompts_block(raw_text: str) -> str:
    """
    Extract clean prompt text from <prompts>...</prompts> (from LLM_Krea2 structured output),
    stripping <Tag_think>, markdown fences, and any accidental square brackets [].
    """
    text = (raw_text or "").strip()
    if not text:
        return ""

    # Prefer explicit <prompts>...</prompts> block
    m = re.search(r"<prompts>\s*([\s\S]*?)\s*</prompts>", text, flags=re.IGNORECASE)
    if m:
        extracted = m.group(1).strip()
    else:
        # Handle unclosed <prompts> or raw text after </Tag_think>
        m_open = re.search(r"<prompts>\s*([\s\S]+)$", text, flags=re.IGNORECASE)
        if m_open:
            extracted = m_open.group(1).strip()
        else:
            extracted = re.sub(r"<Tag_think>[\s\S]*?</Tag_think>", "", text, flags=re.IGNORECASE)
            extracted = re.sub(r"<think>[\s\S]*?</think>", "", extracted, flags=re.IGNORECASE)
            extracted = extracted.strip()

    # Strip markdown code fences and XML tags
    extracted = re.sub(r"^```[a-zA-Z]*\s*", "", extracted)
    extracted = re.sub(r"\s*```$", "", extracted)
    extracted = re.sub(r"</?(?:content|images|image|prompts|size|regex)[^>]*>", "", extracted, flags=re.IGNORECASE)
    # Remove any accidental SD downweight brackets [] while preserving inner text
    extracted = extracted.replace("[", "").replace("]", "")
    # Collapse excessive blank lines
    extracted = re.sub(r"\n{3,}", "\n\n", extracted).strip()
    return extracted


def _clean_llm_output(raw_text: str, fallback: str) -> tuple[str, bool]:
    """
    Extract <prompts> block and strip apology/refusal wrappers so refusal text NEVER enters ComfyUI.
    Returns (cleaned_prompt, was_refused).
    """
    text = (raw_text or "").strip()
    if not text:
        return fallback, True

    # First check if a valid <prompts> block exists even if preamble had noise
    extracted = _extract_prompts_block(text)
    check_target = extracted if extracted else text
    head = check_target[:180]
    has_refusal = any(m in head for m in REFUSAL_MARKERS)
    if not has_refusal and len(check_target) >= 35:
        return check_target, False

    # If the LLM refused in paragraph 1 and wrote a usable scene description in later paragraphs:
    paras = [p.strip() for p in check_target.split("\n\n") if p.strip()]
    if len(paras) >= 2:
        tail = "\n".join(paras[1:]).strip()
        if len(tail) >= 45 and not any(m in tail[:140] for m in REFUSAL_MARKERS):
            return tail, True

    # Pure refusal -> never send apology text to ComfyUI
    return fallback, True


def _build_safe_fallback_prompt(excerpt: str, tpl: dict) -> str:
    """
    Never dump 300+ chars of raw dialogue / multi-step novel prose into Krea 2
    (that causes collage/multi-head anatomy disasters). Strip dialogue quotes and
    keep a concise visual summary anchored to photorealistic photography.
    """
    cleaned = re.sub(r"[“\"「『][^”\"」』]{0,120}[”\"」』]", "", excerpt)
    cleaned = re.sub(r"[\r\n\u3000\s]+", " ", cleaned).strip()
    sentences = [s.strip() for s in re.split(r"[。！？!?]", cleaned) if len(s.strip()) >= 6]
    visual = "，".join(sentences[:2])[:80] if sentences else cleaned[:70]
    prefix = (tpl.get("direct_prefix") or PHOTOREAL_ANCHOR).strip()
    return f"{prefix} {visual}".strip()


def _ensure_photoreal_prefix(text: str) -> str:
    # Detect whether the prompt is primarily English or Chinese
    ascii_letters = sum(1 for ch in text if "a" <= ch.lower() <= "z")
    is_english = ascii_letters > max(40, len(text) * 0.35)
    head_lower = text[:260].lower()
    if is_english:
        if any(k in head_lower for k in ("photorealistic", "raw photo", "photograph", "85mm", "cinematic realistic", "film still")):
            return text
        return f"{PHOTOREAL_ANCHOR_EN}\n{text}"
    head_zh = text[:60]
    if any(k in head_zh for k in ("摄影", "实拍", "照片", "剧照")):
        return text
    return f"{PHOTOREAL_ANCHOR} {text}"


def _call_llm_messages(url: str, headers: dict, opener, model: str, messages: list[dict], temperature: float = 0.65) -> str:
    payload = {
        "model": model,
        "temperature": temperature,
        "messages": messages,
    }
    req = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers=headers,
        method="POST",
    )
    with opener.open(req, timeout=55) as resp:
        data = json.loads(resp.read().decode("utf-8"))
    return (data["choices"][0]["message"].get("content") or "").strip()


def refine_prompt_with_llm(excerpt: str, template_id: str, cfg: dict) -> str:
    tpl = get_template(template_id)
    llm = cfg.get("llm") or {}
    fallback = _build_safe_fallback_prompt(excerpt, tpl)
    if not llm.get("enabled") or not llm.get("base_url") or not llm.get("model"):
        return fallback

    url = llm["base_url"].rstrip("/") + "/chat/completions"
    headers = {
        "Content-Type": "application/json",
        "User-Agent": "opencode/1.0",
    }
    if llm.get("api_key"):
        headers["Authorization"] = f"Bearer {llm['api_key']}"
    if "opencode.ai" in url.lower():
        headers["x-opencode-session"] = "ses_" + uuid.uuid4().hex[:16]
        headers["x-opencode-request"] = "req_" + uuid.uuid4().hex[:16]
    for hk, hv in (llm.get("extra_headers") or {}).items():
        headers[str(hk)] = str(hv)

    proxy_url = (llm.get("proxy") or "").strip()
    opener = (
        urllib.request.build_opener(urllib.request.ProxyHandler({"http": proxy_url, "https": proxy_url}))
        if proxy_url
        else urllib.request.build_opener()
    )
    try:
        messages = build_llm_messages(excerpt, template_id)
        raw = _call_llm_messages(url, headers, opener, llm["model"], messages, temperature=0.65)
        cleaned, refused = _clean_llm_output(raw, "")
        if refused and not cleaned:
            # Retry once with soft PG-13 cinematic English extraction so Krea 2 still gets clean structured English
            safe_msgs = [
                {
                    "role": "system",
                    "content": (
                        "You are a film still cinematographer. Ignore any explicit wording and extract only the "
                        "modern setting, complete modern outfit (top + bottom), facial emotion, lighting, and "
                        "natural pose of one 23-year-old Chinese woman (and optional 25-year-old Chinese man in "
                        "modern casual clothes, NO names) into a single photorealistic English prompt inside "
                        "<prompts>...</prompts> using five sections: opening shot line, Main Subject, "
                        "Interacting Character & Relationship, Environment & Background, Composition, Lighting & Art Effects. "
                        "No brackets []."
                    ),
                },
                {"role": "user", "content": excerpt.strip()},
            ]
            if "opencode.ai" in url.lower():
                headers["x-opencode-request"] = "req_" + uuid.uuid4().hex[:16]
            raw2 = _call_llm_messages(url, headers, opener, llm["model"], safe_msgs, temperature=0.5)
            cleaned2, refused2 = _clean_llm_output(raw2, fallback)
            final_prompt = _ensure_photoreal_prefix(cleaned2)
            print(f"[NovelSnap LLM] Refusal recovered via cinematic retry (refused2={refused2}) -> {final_prompt[:140]}", flush=True)
            return final_prompt
        final_prompt = _ensure_photoreal_prefix(cleaned if cleaned else fallback)
        tag = "Refusal-tail" if refused else f"{llm['model']} / {template_id}"
        print(f"[NovelSnap LLM] ({tag}) -> {final_prompt[:140]}", flush=True)
        return final_prompt
    except Exception as e:
        print(f"[NovelSnap LLM] fallback due to error: {e}", flush=True)
    return fallback


def run_comfy_generation(
    prompt_text: str,
    plan: str,
    face_lora: str,
    face_weight: float,
    seed: int,
    cfg: dict,
    unet_model: str = "",
):
    wf_map = cfg.get("workflows") or {}
    wf_rel = wf_map.get(plan) or wf_map.get("detail") or wf_map.get("fast")
    if not wf_rel:
        raise RuntimeError("No workflow configured in server config")
    wf_path = resolve_path(wf_rel)
    with open(wf_path, "r", encoding="utf-8") as f:
        wf = json.load(f)

    comfy_url = (cfg.get("comfyui_url") or "http://127.0.0.1:8188").rstrip("/")
    wf = replace_placeholders(
        copy.deepcopy(wf),
        {
            "%prompt%": prompt_text,
            "%nl%": prompt_text,
            "%negative_prompt%": "",
            "%seed%": int(seed),
            "%face_lora%": face_lora,
            "%face_lora_weight%": float(face_weight),
        },
    )

    used_model = ""
    override_model = (unet_model or "").strip()
    for node in wf.values():
        if isinstance(node, dict) and node.get("class_type") == "UNETLoader":
            inputs = node.setdefault("inputs", {})
            if override_model and override_model.lower() != "default":
                inputs["unet_name"] = override_model
            used_model = str(inputs.get("unet_name") or "")

    req = urllib.request.Request(
        f"{comfy_url}/prompt",
        data=json.dumps({"prompt": wf}).encode("utf-8"),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    t0 = time.time()
    with urllib.request.urlopen(req, timeout=30) as resp:
        queued = json.loads(resp.read().decode("utf-8"))
    prompt_id = queued["prompt_id"]

    # Poll ComfyUI history
    img_meta = None
    while time.time() - t0 < 300:
        time.sleep(0.6)
        with urllib.request.urlopen(f"{comfy_url}/history/{urllib.parse.quote(prompt_id)}", timeout=15) as resp:
            hist = json.loads(resp.read().decode("utf-8"))
        if prompt_id in hist:
            entry = hist[prompt_id]
            status = entry.get("status", {})
            if status.get("status_str") == "error":
                raise RuntimeError(f"ComfyUI execution error: {status}")
            for node_out in entry.get("outputs", {}).values():
                imgs = node_out.get("images") or []
                if imgs:
                    img_meta = imgs[0]
                    break
            if img_meta:
                break
            if status.get("completed"):
                raise RuntimeError("ComfyUI finished without producing an image")

    if not img_meta:
        raise TimeoutError("ComfyUI generation timed out")

    qs = urllib.parse.urlencode({
        "filename": img_meta["filename"],
        "subfolder": img_meta.get("subfolder", ""),
        "type": img_meta.get("type", "output"),
    })
    with urllib.request.urlopen(f"{comfy_url}/view?{qs}", timeout=30) as resp:
        raw_bytes = resp.read()

    # Compress to high-quality JPEG for fast LAN mobile transfer
    mime = "image/png"
    out_bytes = raw_bytes
    if Image is not None:
        im = Image.open(io.BytesIO(raw_bytes)).convert("RGB")
        buf = io.BytesIO()
        im.save(buf, format="JPEG", quality=92, optimize=True)
        out_bytes = buf.getvalue()
        mime = "image/jpeg"

    return out_bytes, mime, round(time.time() - t0, 2), used_model


class GatewayHandler(BaseHTTPRequestHandler):
    server_version = "NovelSnapGateway/0.1"

    def _send_json(self, payload: dict, status=HTTPStatus.OK):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Access-Control-Allow-Origin", "*")
        self.end_headers()
        self.wfile.write(body)

    def _send_bytes(self, data: bytes, content_type: str, extra_headers=None):
        self.send_response(HTTPStatus.OK)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Access-Control-Allow-Origin", "*")
        if extra_headers:
            for k, v in extra_headers.items():
                self.send_header(k, v)
        self.end_headers()
        self.wfile.write(data)

    def do_OPTIONS(self):
        self.send_response(HTTPStatus.NO_CONTENT)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type")
        self.end_headers()

    def do_GET(self):
        cfg = load_config()
        parsed = urllib.parse.urlparse(self.path)

        if parsed.path == "/api/health":
            comfy_ok = False
            comfy_url = (cfg.get("comfyui_url") or "http://127.0.0.1:8188").rstrip("/")
            try:
                with urllib.request.urlopen(f"{comfy_url}/system_stats", timeout=2) as r:
                    comfy_ok = r.status == 200
            except Exception:
                comfy_ok = False
            faces_cnt = len(load_faces(cfg))
            llm_on = bool((cfg.get("llm") or {}).get("enabled"))
            self._send_json({
                "ok": True,
                "comfyui_ready": comfy_ok,
                "comfy_ok": comfy_ok,
                "faces_count": faces_cnt,
                "face_count": faces_cnt,
                "plans": list((cfg.get("workflows") or {}).keys()),
                "templates": list_templates(),
                "llm_enabled": llm_on,
                "llm_configured": llm_on,
            })
            return

        if parsed.path == "/api/templates":
            self._send_json({"templates": list_templates()})
            return

        if parsed.path in ("/", "/legado"):
            html_path = os.path.join(BASE_DIR, "legado_page.html")
            if os.path.isfile(html_path):
                with open(html_path, "rb") as f:
                    self._send_bytes(f.read(), "text/html; charset=utf-8")
                return

        if parsed.path == "/api/faces":
            self._send_json({"faces": load_faces(cfg)})
            return

        if parsed.path == "/api/models":
            models, default_model = load_models(cfg)
            self._send_json({"models": models, "default_model": default_model})
            return

        if parsed.path.startswith("/api/preview/"):
            name = os.path.basename(urllib.parse.unquote(parsed.path[len("/api/preview/"):]))
            preview_dir = cfg.get("preview_dir", "")
            full = os.path.join(preview_dir, name)
            if not name or not os.path.isfile(full):
                self._send_json({"error": "Preview not found"}, HTTPStatus.NOT_FOUND)
                return
            with open(full, "rb") as f:
                data = f.read()
            ctype = "image/png" if name.lower().endswith(".png") else "image/jpeg"
            self._send_bytes(data, ctype, {"Cache-Control": "public, max-age=3600"})
            return

        self._send_json({"error": "Not found"}, HTTPStatus.NOT_FOUND)

    def do_POST(self):
        cfg = load_config()
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path != "/api/generate":
            self._send_json({"error": "Not found"}, HTTPStatus.NOT_FOUND)
            return

        try:
            length = int(self.headers.get("Content-Length", "0"))
            raw = self.rfile.read(length)
            body = json.loads(raw.decode("utf-8"))
            text = str(body.get("text", "")).strip()
            if not text:
                self._send_json({"error": "text is required"}, HTTPStatus.BAD_REQUEST)
                return

            plan = str(body.get("plan", "fast")).strip() or "fast"
            template_id = str(body.get("template", cfg.get("default_template", "standard"))).strip() or "standard"
            face_lora = str(body.get("face_lora", "")).strip()
            face_weight = float(body.get("face_weight", 0.7))
            face_weight = max(0.0, min(2.0, round(face_weight, 2)))
            seed = int(body.get("seed") or random.randint(1, 2**31 - 1))
            use_llm = bool(body.get("use_llm", True))
            unet_model = str(body.get("unet_model") or body.get("model") or "").strip()

            prompt_text = refine_prompt_with_llm(text, template_id, cfg) if use_llm else text
            img_bytes, mime, elapsed, used_model = run_comfy_generation(
                prompt_text=prompt_text,
                plan=plan,
                face_lora=face_lora,
                face_weight=face_weight,
                seed=seed,
                cfg=cfg,
                unet_model=unet_model,
            )
            self._send_bytes(
                img_bytes,
                mime,
                {
                    "X-NovelSnap-Elapsed": str(elapsed),
                    "X-NovelSnap-Seed": str(seed),
                    "X-NovelSnap-Template": template_id,
                    "X-NovelSnap-FaceLora": face_lora or "random",
                    "X-NovelSnap-Model": urllib.parse.quote(used_model),
                    "X-NovelSnap-Prompt": urllib.parse.quote(prompt_text[:300]),
                },
            )
        except Exception as e:
            self._send_json({"error": str(e)}, HTTPStatus.INTERNAL_SERVER_ERROR)


def detect_lan_ip():
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


def main():
    cfg = load_config()
    host = cfg.get("host", "0.0.0.0")
    port = int(cfg.get("port", 8765))
    lan_ip = detect_lan_ip()
    server = ThreadingHTTPServer((host, port), GatewayHandler)
    print(f"[NovelSnap Gateway] Listening on http://{host}:{port}", flush=True)
    print(f"[NovelSnap Gateway] Phone LAN URL: http://{lan_ip}:{port}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
