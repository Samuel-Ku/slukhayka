import importlib.util
from pathlib import Path

_src = Path(__file__).with_name("promo_watch.py")
_spec = importlib.util.spec_from_file_location("promo_watch", _src)
_mod = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_mod)
globals().update({k: v for k, v in vars(_mod).items() if not k.startswith("__")})
