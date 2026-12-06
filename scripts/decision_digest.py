import importlib.util
from pathlib import Path

_src = Path(__file__).with_name("owner_decision_digest.py")
_spec = importlib.util.spec_from_file_location("owner_decision_digest", _src)
_mod = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_mod)
globals().update({k: v for k, v in vars(_mod).items() if not k.startswith("__")})
