import importlib.util
from pathlib import Path
_base = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("_project_profile_impl", _base / "project_profile.py")
_mod = importlib.util.module_from_spec(_spec)
import sys
sys.modules["_project_profile_impl"] = _mod
_spec.loader.exec_module(_mod)
globals().update({k: v for k, v in vars(_mod).items() if not k.startswith("__")})
