import importlib.util
from pathlib import Path

BASE = Path(__file__).resolve().parents[1]
src = BASE / "tests" / "test_promo_watch.py"
spec = importlib.util.spec_from_file_location("test_promo_watch_alias", src)
mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mod)
for _name in dir(mod):
    if not _name.startswith("__"):
        globals()[_name] = getattr(mod, _name)
